import { useEffect, useRef, useState } from 'react'
import { useStore } from '../store'

const PROMPTS = ['What games are coming up in New York?', 'Dinner near Madison Square Garden', 'Which perks do I get at Kaseya Center?']

export default function Concierge() {
  const { messages, sending, send, signedIn } = useStore()
  const [draft, setDraft] = useState('')
  const end = useRef<HTMLDivElement>(null)

  useEffect(() => {
    end.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages, sending])

  const submit = (text: string) => {
    setDraft('')
    send(text.trim())
  }

  return (
    <section className="card chat">
      <div className="head">
        <h2>Concierge</h2>
        <span className="muted small">{signedIn ? 'Using your Bilt account' : 'Not signed in to Bilt: answers use sample data only'}</span>
      </div>
      <div className="log" aria-live="polite">
        {messages.map((m, i) => <p key={i} className={`msg ${m.from}`}>{m.text}</p>)}
        {sending && <p className="msg concierge muted">Thinking…</p>}
        <div ref={end} />
      </div>
      {messages.length <= 1 && (
        <div className="chips">
          {PROMPTS.map((p) => <button key={p} className="chip" onClick={() => submit(p)}>{p}</button>)}
        </div>
      )}
      <form className="row" onSubmit={(e) => { e.preventDefault(); submit(draft) }}>
        <input value={draft} onChange={(e) => setDraft(e.target.value)} placeholder="Taking my brother to the Knicks game Saturday…" aria-label="Message the concierge" />
        <button disabled={!draft.trim() || sending}>Send</button>
      </form>
    </section>
  )
}
