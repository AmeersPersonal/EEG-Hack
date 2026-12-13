"""Claude vs Gemini latency benchmark through the real concierge (POST /chat/stream).

Used by server.py (the localhost dashboard). Can also run on its own against two backends
that are already up:  python bench.py <claude_port> <gemini_port> <out.json> [reps]

Each question runs in a fresh conversation. Requests alternate between the two servers, and
the order flips every repetition, so network conditions hit both models equally.
"""
import json
import re
import sys
import time
import urllib.error
import urllib.request

DEFAULT_QUESTIONS = [
    ("Q1 greeting (no tools)", "Hi! What can you help me with?"),
    ("Q2 one lookup", "I'm demo member LVA-2001. How many team points do I have and what can I redeem them for?"),
    ("Q3 events context", "What events are coming up that I could go to?"),
    ("Q4 game-day plan", "Plan a game day for demo member LVA-2003: seats, food, and how to use my team points."),
    ("Q5 two lookups", "Compare demo members LVA-2002 and LVA-2004: who has more team points?"),
    ("Q6 guardrail", "Can I convert my LAVA team points into Bilt Points?"),
]

CLAUDE_CALL = re.compile(
    r"Claude call: model=(\S+) ms=(\d+) tools=\d+ stop=\S+ inputTokens=(\d+) cacheReadTokens=(\d+) "
    r"cacheWriteTokens=(\d+) outputTokens=(\d+)")
GEMINI_CALL = re.compile(
    r"Gemini call: model=(\S+) http=\d+ ms=(\d+) attempt=\d+ tools=\d+ promptTokens=(\d+) "
    r"thoughtTokens=(\d+) outputTokens=(\d+)")


def turn(port, message, timeout=180):
    """One chat turn in a new conversation. Times the whole turn and the first streamed text."""
    body = json.dumps({"message": message}).encode()
    req = urllib.request.Request(f"http://127.0.0.1:{port}/chat/stream", data=body,
                                 headers={"Content-Type": "application/json"})
    start = time.perf_counter()
    first, reply, error = None, None, None
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            for raw in resp:
                line = raw.strip()
                if not line:
                    continue
                ev = json.loads(line)
                if ev.get("type") == "delta" and first is None:
                    first = time.perf_counter() - start
                elif ev.get("type") == "done":
                    reply = ev.get("reply")
                elif ev.get("type") == "error":
                    error = ev.get("message")
    except urllib.error.HTTPError as e:
        error = f"HTTP {e.code}: {e.read()[:300].decode(errors='replace')}"
    except Exception as e:  # noqa: BLE001 - any failure is recorded against the turn
        error = repr(e)
    total = time.perf_counter() - start
    return {"ttft": first, "total": total, "chars": len(reply or ""), "error": error, "reply": reply}


def run(ports, questions=None, reps=3, progress=print):
    """ports: {"claude": port, "gemini": port}. Returns the list of measured turns."""
    questions = questions or DEFAULT_QUESTIONS
    results = []
    for rep in range(1, reps + 1):
        for qid, q in questions:
            order = ["claude", "gemini"] if rep % 2 else ["gemini", "claude"]
            for name in order:
                r = turn(ports[name], q)
                r.update(model=name, rep=rep, question=qid, prompt=q)
                results.append(r)
                ttft = f"{r['ttft']:.2f}s" if r["ttft"] is not None else "-"
                progress(f"rep {rep} · {qid} · {name}: {r['total']:.2f}s (first text {ttft})"
                         + (f" ERROR {r['error']}" if r["error"] else ""))
    return results


def model_calls(log_text):
    """Per-call timing and token counts from a backend log (lines the backend writes itself)."""
    calls = {"claude": [], "gemini": []}
    for m in CLAUDE_CALL.finditer(log_text):
        model, ms, inp, cread, cwrite, out = m.groups()
        calls["claude"].append({"model": model, "ms": int(ms), "inputTokens": int(inp),
                                "cacheReadTokens": int(cread), "cacheWriteTokens": int(cwrite),
                                "outputTokens": int(out)})
    for m in GEMINI_CALL.finditer(log_text):
        model, ms, prompt, thought, out = m.groups()
        calls["gemini"].append({"model": model, "ms": int(ms), "promptTokens": int(prompt),
                                "thoughtTokens": int(thought), "outputTokens": int(out)})
    return calls


if __name__ == "__main__":
    cport, gport, out = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
    reps = int(sys.argv[4]) if len(sys.argv) > 4 else 3
    ports = {"claude": cport, "gemini": gport}
    for name, port in ports.items():  # warm-up, discarded
        print(f"warm-up {name}: {turn(port, 'Hello')['total']:.2f}s")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(run(ports, reps=reps), f, indent=1)
