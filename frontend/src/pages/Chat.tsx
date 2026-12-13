import { useEffect, useRef, useState } from 'react'
import * as api from '../api'
import Rich from '../Rich'
import { useStore } from '../store'
import { readable } from '../turns'

// Free-form chat with the concierge. The reply streams in as the model writes it and is formatted as it grows.
// (The home page is the guided, turn-by-turn concierge; this is the open conversation.)

type Msg = { from: 'me' | 'bot' | 'error'; text: string }
const KEY = 'bilt-concierge-chatmode'
const IDEAS = ['What is happening this week?', 'I am demo member BLT-1003. What can I get with my team points?', 'Plan a dinner before a Knicks game']

function load(): { id: string | null; msgs: Msg[] } {
  try {
    const saved = JSON.parse(sessionStorage.getItem(KEY) ?? '') as { id: string | null; msgs: Msg[] }
    return { id: saved.id, msgs: saved.msgs.filter((m) => m.from !== 'bot' || m.text) } // a reply cut off by leaving the page is not kept
  } catch { return { id: null, msgs: [] } }
}

export default function Chat() {
  const { online, look } = useStore()
  const saved = useRef(load()).current
  const [id, setId] = useState<string | null>(saved.id)
  const [msgs, setMsgs] = useState<Msg[]>(saved.msgs)
  const [draft, setDraft] = useState('')
  const [busy, setBusy] = useState(false)
  const abort = useRef<AbortController | null>(null)
  const lastSent = useRef('')
  const end = useRef<HTMLDivElement>(null)

  useEffect(() => {
    try { sessionStorage.setItem(KEY, JSON.stringify({ id, msgs: msgs.filter((m) => m.from !== 'error' && (m.from !== 'bot' || m.text)) })) } catch { /* storage unavailable */ }
    end.current?.scrollIntoView({ block: 'end' })
  }, [id, msgs])

  useEffect(() => () => abort.current?.abort(), []) // leaving the page stops the stream

  async function send(text: string) {
    const message = text.trim()
    if (!message || busy) return
    lastSent.current = message
    setDraft('')
    setBusy(true)
    setMsgs((m) => [...m, { from: 'me', text: message }, { from: 'bot', text: '' }])
    abort.current = new AbortController()
    const grow = (piece: string) => setMsgs((m) => m.map((x, i) => (i === m.length - 1 ? { ...x, text: x.text + piece } : x)))
    try {
      const reply = await api.chatStream(id, message, grow, abort.current.signal)
      setId(reply.conversationId)
      setMsgs((m) => m.map((x, i) => (i === m.length - 1 ? (reply.reply || x.text ? { from: 'bot', text: reply.reply || x.text } : { from: 'error', text: 'No answer came back. Try again.' }) : x)))
    } catch (e) {
      if (e instanceof DOMException && e.name === 'AbortError') {
        setMsgs((m) => (m.at(-1)?.text ? m : m.slice(0, -1)))
      } else {
        const reason = e instanceof api.BackendError ? e.message : "Can't reach the concierge. Is the backend running?"
        // An unknown conversation (the backend restarted) is not the member's fault: start fresh next time.
        if (reason.startsWith('Unknown conversation')) setId(null)
        setMsgs((m) => [...m.slice(0, -1), { from: 'error', text: reason.includes('_API_KEY') ? 'The concierge is temporarily unavailable. Try again in a moment.' : reason }])
      }
    }
    setBusy(false)
  }

  return (
    <div className="chatmode">
      <div className="thread" role="log" aria-live="polite" aria-label="Conversation">
        {msgs.length === 0 && (
          <div className="hero">
            <p className="muted">Ask {look.name} anything about your Bilt account, events or dining.</p>
            <div className="chips">{IDEAS.map((s) => <button key={s} type="button" className="chip" disabled={!online || busy} onClick={() => send(s)}>{s}</button>)}</div>
          </div>
        )}
        {msgs.map((m, i) => (
          <div key={i} className={`line ${m.from === 'me' ? 'from-me' : 'from-concierge'}`}>
            {m.from === 'bot' && <img className="avatar" src="/pigeon-avatar.png" alt="" />}
            <div className={`bubble ${m.from === 'error' ? 'error-bubble' : ''}`}>
              {m.from === 'error' ? <><p>{m.text}</p>{!busy && lastSent.current && <button type="button" className="link" onClick={() => { setMsgs((x) => x.slice(0, -2)); void send(lastSent.current) }}>Try again</button>}</>
                : m.from === 'me' ? <p>{m.text}</p>
                : m.text ? <Rich text={m.text} />
                  : <span className="typing" aria-hidden="true"><span /><span /><span /></span>}
            </div>
          </div>
        ))}
        <div ref={end} />
      </div>
      <form className="composer" onSubmit={(e) => { e.preventDefault(); void send(draft) }}>
        <input value={draft} onChange={(e) => setDraft(e.target.value)} placeholder={online ? `Message ${look.name}` : 'Backend offline'} disabled={!online} maxLength={4000} aria-label="Message" />
        {busy ? <button type="button" className="ghost" onClick={() => abort.current?.abort()}>Stop</button>
          : <button type="submit" disabled={!online || !draft.trim()}>Send</button>}
        {msgs.length > 0 && !busy && <button type="button" className="ghost" onClick={() => { setId(null); setMsgs([]) }}>New chat</button>}
      </form>
    </div>
  )
}
