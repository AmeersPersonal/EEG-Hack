"""Localhost dashboard for the Claude vs Gemini concierge benchmark.

    python benchmark/server.py            then open http://localhost:8787

"Run benchmark" starts two copies of the backend jar (both read backend/.env as usual):
  - port 8090: normal setup, Claude answers (Gemini only if Claude fails, as in production)
  - port 8091: a deliberately invalid Anthropic key and a 10-hour backup cooldown, so after
               the discarded warm-up turn every answer comes from Gemini
runs the questions, saves the run to benchmark/runs/, and stops both backends.
This server never reads or sends API keys. Loopback only.
"""
import glob
import json
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import traceback
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import bench

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(HERE)
BACKEND = os.path.join(REPO, "backend")
RUNS = os.path.join(HERE, "runs")
PORT = int(os.environ.get("BENCH_PORT", "8787"))
BACKEND_PORTS = {"claude": 8090, "gemini": 8091}
EXTRA_ARGS = {
    "claude": [],
    "gemini": ["--anthropic.api-key=sk-ant-benchmark-invalid", "--ai.fallback-cooldown=PT10H"],
}
MAX_REPS = 5
MAX_CUSTOM = 10

state = {"running": False, "log": [], "done": 0, "total": 0, "error": None, "runId": None}
lock = threading.Lock()


def say(line):
    with lock:
        state["log"].append(f"{datetime.now():%H:%M:%S}  {line}")


def find_java():
    """The backend targets Java 23: BENCH_JAVA, then JAVA_HOME, then common install folders."""
    candidates = [os.environ.get("BENCH_JAVA")]
    if os.environ.get("JAVA_HOME"):
        candidates.append(os.path.join(os.environ["JAVA_HOME"], "bin", "java"))
    for pattern in ("C:/Program Files/Eclipse Adoptium/jdk-2[3-9]*", "C:/Program Files/Java/*jdk-2[3-9]*",
                    "C:/Program Files/Java/jdk-2[3-9]*", os.path.expanduser("~/.jdks/*2[3-9]*")):
        candidates += [os.path.join(p, "bin", "java") for p in sorted(glob.glob(pattern), reverse=True)]
    candidates.append(shutil.which("java"))
    for java in filter(None, candidates):
        exe = java if os.path.exists(java) else java + ".exe"
        if not os.path.exists(exe):
            continue
        out = subprocess.run([exe, "-version"], capture_output=True, text=True).stderr
        try:
            major = int(out.split('"')[1].split(".")[0])
        except (IndexError, ValueError):
            continue
        if major >= 23:
            return exe
    raise RuntimeError("No Java 23+ found. Install it or set BENCH_JAVA to its java executable.")


def find_jar():
    jars = sorted(glob.glob(os.path.join(BACKEND, "target", "backend-*.jar")), key=os.path.getmtime)
    if not jars:
        raise RuntimeError("Backend jar not found. Build it first: cd backend && ./mvnw -DskipTests package")
    return jars[-1]


def port_busy(port):
    with socket.socket() as s:
        return s.connect_ex(("127.0.0.1", port)) == 0


def start_backends(run_id):
    java, jar = find_java(), find_jar()
    say(f"Java: {java}")
    say(f"Jar: {os.path.relpath(jar, REPO)}")
    procs, logs = {}, {}
    for name, port in BACKEND_PORTS.items():
        if port_busy(port):
            raise RuntimeError(f"Port {port} is already in use; stop whatever is running there and retry.")
        logs[name] = os.path.join(RUNS, "logs", f"{run_id}-{name}.log")
        os.makedirs(os.path.dirname(logs[name]), exist_ok=True)
        cmd = [java, "-jar", jar, f"--server.port={port}", "--sports.refresh.on-startup=false"] + EXTRA_ARGS[name]
        procs[name] = subprocess.Popen(cmd, cwd=BACKEND, stdout=open(logs[name], "w", encoding="utf-8"),
                                       stderr=subprocess.STDOUT)
        say(f"Starting {name} backend on port {port} (pid {procs[name].pid})")
    deadline = time.time() + 120
    pending = set(procs)
    while pending and time.time() < deadline:
        for name in list(pending):
            text = open(logs[name], encoding="utf-8", errors="replace").read()
            if "Started BackendApplication" in text:
                pending.discard(name)
                say(f"{name} backend is up")
            elif procs[name].poll() is not None:
                raise RuntimeError(f"{name} backend exited at startup; see {os.path.relpath(logs[name], REPO)}")
        time.sleep(1)
    if pending:
        raise RuntimeError(f"Backends did not start within 2 minutes: {', '.join(pending)}")
    return procs, logs


def stop_backends(procs):
    for name, p in procs.items():
        if p.poll() is None:
            p.terminate()
            try:
                p.wait(timeout=15)
            except subprocess.TimeoutExpired:
                p.kill()
            say(f"Stopped {name} backend (pid {p.pid})")


def benchmark(reps, questions):
    run_id = datetime.now().strftime("%Y-%m-%dT%H-%M-%S")
    with lock:
        state.update(running=True, log=[], done=0, total=reps * len(questions) * 2, error=None, runId=None)
    procs = {}
    try:
        started = datetime.now().isoformat(timespec="seconds")
        procs, logs = start_backends(run_id)
        for name, port in BACKEND_PORTS.items():
            r = bench.turn(port, "Hello")
            say(f"Warm-up {name} (not counted): {r['total']:.2f}s" + (f" ERROR {r['error']}" if r["error"] else ""))
        offsets = {name: os.path.getsize(path) for name, path in logs.items()}

        def progress(line):
            with lock:
                state["done"] += 1
            say(line)

        results = bench.run(BACKEND_PORTS, questions, reps, progress)
        time.sleep(0.5)  # let the backends flush their last log lines
        calls, routing = {}, {}
        for name, path in logs.items():
            with open(path, encoding="utf-8", errors="replace") as f:
                f.seek(offsets[name])
                found = bench.model_calls(f.read())
            calls[name] = found[name]
            routing[name] = {k: len(v) for k, v in found.items()}
        run = {"id": run_id, "started": started, "finished": datetime.now().isoformat(timespec="seconds"),
               "reps": reps, "questions": [{"id": q[0], "prompt": q[1]} for q in questions],
               "results": results, "calls": calls, "routing": routing}
        with open(os.path.join(RUNS, f"{run_id}.json"), "w", encoding="utf-8") as f:
            json.dump(run, f, indent=1)
        with lock:
            state["runId"] = run_id
        say(f"Saved run {run_id}")
    except Exception as e:  # noqa: BLE001 - surfaced on the dashboard
        traceback.print_exc()
        with lock:
            state["error"] = str(e)
        say(f"FAILED: {e}")
    finally:
        stop_backends(procs)
        with lock:
            state["running"] = False


def list_runs():
    out = []
    for path in sorted(glob.glob(os.path.join(RUNS, "*.json")), reverse=True):
        with open(path, encoding="utf-8") as f:
            run = json.load(f)
        out.append({"id": run["id"], "started": run["started"], "reps": run["reps"],
                    "questions": len(run["questions"]), "label": run.get("label")})
    return out


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in ("/", "/index.html"):
            with open(os.path.join(HERE, "index.html"), "rb") as f:
                return self.send(200, f.read(), "text/html; charset=utf-8")
        if path == "/api/runs":
            return self.send(200, list_runs())
        if path.startswith("/api/runs/"):
            run_id = os.path.basename(path)
            file = os.path.join(RUNS, f"{run_id}.json")
            if not os.path.isfile(file):
                return self.send(404, {"error": "no such run"})
            with open(file, "rb") as f:
                return self.send(200, f.read())
        if path == "/api/status":
            with lock:
                return self.send(200, dict(state))
        if path == "/api/defaults":
            return self.send(200, {"questions": [{"id": q[0], "prompt": q[1]} for q in bench.DEFAULT_QUESTIONS],
                                   "maxReps": MAX_REPS, "maxCustom": MAX_CUSTOM, "ports": BACKEND_PORTS})
        self.send(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/api/run":
            return self.send(404, {"error": "not found"})
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
            reps = int(body.get("reps", 3))
        except (ValueError, TypeError):
            return self.send(400, {"error": "bad request"})
        if not 1 <= reps <= MAX_REPS:
            return self.send(400, {"error": f"reps must be 1-{MAX_REPS}"})
        custom = [q.strip() for q in body.get("questions") or [] if isinstance(q, str) and q.strip()]
        if len(custom) > MAX_CUSTOM:
            return self.send(400, {"error": f"at most {MAX_CUSTOM} questions"})
        questions = [(f"C{i + 1} {q[:28]}", q[:2000]) for i, q in enumerate(custom)] or bench.DEFAULT_QUESTIONS
        with lock:
            if state["running"]:
                return self.send(409, {"error": "a run is already in progress"})
            state["running"] = True
        threading.Thread(target=benchmark, args=(reps, questions), daemon=True).start()
        self.send(202, {"started": True})


if __name__ == "__main__":
    os.makedirs(RUNS, exist_ok=True)
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print(f"Benchmark dashboard: http://localhost:{PORT}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        sys.exit(0)
