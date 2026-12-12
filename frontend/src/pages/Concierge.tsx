import { useEffect, useRef, useState } from 'react'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import type { Turn } from '../turns'

// Chat mode: the same conversation as the main page, shown as a normal chat.
// The latest question's options and the latest offer's buttons work here too.

export default function Concierge() {
  const { entries, busy, send, addOffer, skipOffer, restart, retry } = useStore()
  const [draft, setDraft] = useState('')
  const end = useRef<HTMLDivElement>(null)
  const lastTurnIndex = entries.map((e) => e.from).lastIndexOf('concierge')

  useEffect(() => {
    end.current?.scrollIntoView({ behavior: 'smooth' })
  }, [entries.length, busy])

  const submit = () => {
    const text = draft.trim()
    if (!text) return
    setDraft('')
    send({ message: text })
  }

  return (
    <section className="card chat">
      <div className="head">
        <h2>Chat mode</h2>
        <div className="row-inline">
          <Link to="/" className="link">Back to the concierge</Link>
          {entries.length > 0 && <button className="link" onClick={restart} disabled={busy}>Start over</button>}
        </div>
      </div>
      <div className="log" aria-live="polite">
        {entries.length === 0 && <p className="msg concierge">What are we planning?</p>}
        {entries.map((e, i) => {
          if (e.from === 'me') return <p key={i} className="msg me">{e.text}</p>
          if (e.from === 'error') return (
            <div key={i} className="msg error">{e.text} {i === entries.length - 1 && <button className="link" onClick={retry}>Try again</button>}</div>
          )
          return <Bubble key={i} turn={e.turn} live={i === lastTurnIndex && !busy}
            onAnswer={(label, value) => send({ answers: { [label]: value } })}
            onAdd={() => e.turn.offer && addOffer(e.turn.offer)} onSkip={() => e.turn.offer && skipOffer(e.turn.offer)} />
        })}
        {busy && <p className="msg concierge muted">Thinking…</p>}
        <div ref={end} />
      </div>
      <form className="row" onSubmit={(e) => { e.preventDefault(); submit() }}>
        <input value={draft} onChange={(e) => setDraft(e.target.value)} placeholder="Type anything…" aria-label="Message the concierge" />
        <button disabled={!draft.trim() || busy}>Send</button>
      </form>
    </section>
  )
}

function Bubble({ turn, live, onAnswer, onAdd, onSkip }: { turn: Turn; live: boolean; onAnswer: (label: string, value: string) => void; onAdd: () => void; onSkip: () => void }) {
  const q = turn.question
  const o = turn.offer
  return (
    <div className="msg concierge">
      {turn.say && <p>{turn.say}</p>}
      {turn.kind === 'question' && q && (
        <>
          {q.prompt && q.prompt !== turn.say && <p><strong>{q.prompt}</strong></p>}
          {live && q.fields.flatMap((f) => (f.options ?? []).map((opt) => (
            <button key={f.id + opt} className="chip" onClick={() => onAnswer(f.label || f.id, opt)}>{opt}</button>
          )))}
        </>
      )}
      {turn.kind === 'offer' && o && (
        <div className="mini-offer">
          <strong>{o.title}</strong>
          <span className="muted">{[o.when, o.where].filter(Boolean).join(' · ')}</span>
          <span>{o.reason}</span>
          <span>{o.priceCents != null ? dollars(o.priceCents) : 'No price in the data yet'}{o.simulated ? ' · simulated' : ''}</span>
          {live && (
            <span className="row-inline">
              <button onClick={onAdd}>Add to cart</button>
              <button className="ghost" onClick={onSkip}>Skip</button>
            </span>
          )}
        </div>
      )}
    </div>
  )
}
