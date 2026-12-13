import Rich from '../Rich'
import { useEffect, useRef, useState } from 'react'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import { payable } from '../turns'
import type { Entry, Field, Offer, Question, Turn } from '../turns'

// The concierge, Muse style: talk to your pigeon like messaging a person. It asks short questions
// (answers pre-filled as chips), brings one find at a time, and never adds anything without your OK.
// Everything it did and plans to do is in Activity.

const STARTERS = ['Knicks game with my brother', 'Dinner before a game this weekend', 'Surprise me']

export default function Main() {
  const { entries, busy, send, restart, look, online, signedIn, signIn, presenter } = useStore()
  const started = entries.length > 0
  const end = useRef<HTMLDivElement>(null)
  const last = entries[entries.length - 1]

  useEffect(() => {
    if (started) end.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [entries.length, busy, started])

  return (
    <div className="home">
      <section className={`convo ${started ? 'is-talking' : 'is-hero'}`}>
        {!started ? (
          <div className="hero">
            <div className="hero-perch"><div id="pigeon-perch" /></div>
            <p className="eyebrow">Hi, I'm {look.name} · your Bilt concierge</p>
            <h1 className="hero-title">What are we planning?</h1>
            <div className="chips center">
              {STARTERS.map((s) => <button type="button" key={s} className="chip" onClick={() => send({ message: s })} disabled={busy}>{s}</button>)}
            </div>
          </div>
        ) : (
          <div className="thread" aria-live="polite">
            <div className="thread-top">
              <span className="eyebrow">Today</span>
              <button className="link" onClick={restart} disabled={busy}>New plan</button>
            </div>
            {entries.map((e, i) => <Line key={i} entry={e} index={i} entries={entries} />)}
            {busy && (
              <div className="line from-concierge">
                <Avatar />
                <p className="bubble typing" role="status" aria-label={`${look.name} is thinking`}><span /><span /><span /></p>
              </div>
            )}
            {last?.from === 'error' && !busy && (
              <ErrorLine
                text={last.text.includes('GEMINI_API_KEY') ? 'The concierge is temporarily unavailable. Try again in a moment.' : last.text}
                canRetry={!!last.input || (entries.length === 2 && entries[0].from === 'me')}
              />
            )}
            <div ref={end} className="thread-end" />
          </div>
        )}

        <Composer started={started} />

        {online && !signedIn && !presenter && (
          <p className="fineprint center">
            Planning for a sample member (simulated data). <button className="link" onClick={signIn}>Sign in with Bilt</button> to use your account.
          </p>
        )}
      </section>
    </div>
  )
}

/* ---------------- one line of the thread ---------------- */

function Line({ entry, index, entries }: { entry: Entry; index: number; entries: Entry[] }) {
  const { busy } = useStore()
  if (entry.from === 'me') return <div className="line from-me"><p className="bubble">{entry.text}</p></div>
  if (entry.from === 'error') return null // shown at the end with a retry, only while it is the latest line
  const turn = entry.turn
  const live = !busy && index === entries.length - 1
  return (
    <div className="line from-concierge">
      <Avatar />
      <div className="said">
        {(turn.say || turn.question?.prompt) && (
          <div className="bubble">
            {turn.say && <Rich text={turn.say} />}
            {turn.kind === 'question' && turn.question?.prompt && turn.question.prompt !== turn.say && <p className="ask">{turn.question.prompt}</p>}
          </div>
        )}
        {turn.kind === 'question' && turn.question && live && <Reply question={turn.question} />}
        {turn.kind === 'offer' && turn.offer && <Approval offer={turn.offer} outcome={outcome(entries, index)} live={live} />}
        {turn.kind === 'done' && live && <Done turn={turn} />}
      </div>
    </div>
  )
}

/** What the member did with the offer at `index`: the next line of theirs says Add or Skip. */
function outcome(entries: Entry[], index: number): 'added' | 'skipped' | null {
  const next = entries.slice(index + 1).find((e) => e.from === 'me')
  if (!next || next.from !== 'me') return null
  if (next.text.startsWith('Add ')) return 'added'
  if (next.text.startsWith('Skip ')) return 'skipped'
  return null
}

function Avatar() {
  const { look } = useStore()
  return <span className="avatar" aria-hidden="true" title={look.name}><img src="/pigeon-avatar.png" alt="" /></span>
}

function ErrorLine({ text, canRetry }: { text: string; canRetry: boolean }) {
  const { retry } = useStore()
  return (
    <div className="line from-concierge">
      <Avatar />
      <div className="bubble error-bubble">
        <p>{text}</p>
        {canRetry && <button className="link" onClick={retry}>Try again</button>}
      </div>
    </div>
  )
}

/* ---------------- the question's answer sheet ---------------- */

function Reply({ question }: { question: Question }) {
  const { send, busy } = useStore()
  const [answers, setAnswers] = useState<Record<string, string>>({})
  const set = (f: Field, v: string) => setAnswers((a) => ({ ...a, [f.label || f.id]: v }))
  const value = (f: Field) => answers[f.label || f.id] ?? ''
  const ready = Object.values(answers).some((v) => v.trim())
  const fields: Field[] = Array.isArray(question.fields) && question.fields.length && question.fields.every(f => f?.id)
    ? question.fields
    : [{ id: 'answer', label: 'Your answer', type: 'text', placeholder: 'Your answer' }]
  const onlyChips = fields.length === 1 && fields[0].type === 'choice' && (fields[0].options?.length ?? 0) > 0

  return (
    <form className="sheet" onSubmit={(e) => { e.preventDefault(); if (ready) send({ answers }) }}>
      {fields.map((f) => (
        <div className="field" key={f.id}>
          {fields.length > 1 && <span className="label">{f.label}</span>}
          {(f.type === 'choice' || f.type === 'multi') && f.options?.length ? (
            <div className="chips" role="group" aria-label={f.label}>
              {f.options.map((o) => {
                const picked = f.type === 'multi' ? value(f).split(', ').includes(o) : value(f) === o
                return (
                  <button type="button" key={o} className={`chip ${picked ? 'on' : ''}`} aria-pressed={picked} disabled={busy}
                    onClick={() => {
                      if (onlyChips) return send({ answers: { [f.label || f.id]: o } }) // one tap answers
                      if (f.type === 'multi') {
                        const cur = value(f) ? value(f).split(', ') : []
                        set(f, (picked ? cur.filter((x) => x !== o) : [...cur, o]).join(', '))
                      } else set(f, picked ? '' : o)
                    }}>
                    {o}
                  </button>
                )
              })}
            </div>
          ) : (
            <input type={f.type === 'number' ? 'number' : f.type === 'date' ? 'date' : 'text'} value={value(f)} placeholder={f.placeholder ?? ''}
              aria-label={f.label} onChange={(e) => set(f, e.target.value)} />
          )}
        </div>
      ))}
      {!onlyChips && <div className="actions"><button className="small-btn" disabled={!ready || busy}>Continue</button></div>}
    </form>
  )
}

/* ---------------- an offer: nothing happens without the member's OK ---------------- */

function Approval({ offer, outcome, live }: { offer: Offer; outcome: 'added' | 'skipped' | null; live: boolean }) {
  const { addOffer, skipOffer, busy, look } = useStore()
  const resolved = outcome != null
  return (
    <article className={`approval ${resolved ? 'resolved' : ''} ${outcome ?? ''}`}>
      <header className="approval-head">
        <span className="ok-mark" aria-hidden="true" />
        {resolved ? (outcome === 'added' ? 'You approved: added to cart' : 'You passed on this') : `${look.name} needs your OK`}
        <span className="spacer" />
        <span className={`partner ${offer.partner.toLowerCase()}`}>{offer.partner}</span>
        {offer.simulated && <span className="tag">simulated</span>}
      </header>
      <h3>{offer.title}</h3>
      {(offer.when || offer.where) && <p className="meta">{[offer.when, offer.where].filter(Boolean).join(' · ')}</p>}
      {!resolved && offer.perk && <p className="perkline">{offer.perk}</p>}
      {!resolved && <p className="why">{offer.reason}</p>}
      <footer className="approval-foot">
        <p className="price">
          {payable(offer.priceCents) ? dollars(offer.priceCents) : <span className="muted">No price in the data yet</span>}
          {offer.pointsCost != null && <span className="pts">{offer.pointsCost.toLocaleString()} {offer.pointsCurrency ?? 'points'}</span>}
        </p>
        {!resolved && live && (
          <div className="actions">
            <button className="ghost small-btn" onClick={() => skipOffer(offer)} disabled={busy}>Not now</button>
            <button className="small-btn" onClick={() => addOffer(offer)} disabled={busy || !payable(offer.priceCents)}>Add to cart</button>
          </div>
        )}
      </footer>
    </article>
  )
}

function Done({ turn }: { turn: Turn }) {
  const { restart, cart } = useStore()
  return (
    <div className="sheet">
      <p className="muted">{cart.length ? `${cart.length} in your cart. Nothing is charged until you check out.` : turn.say ? 'Nothing in your cart yet.' : ''}</p>
      <div className="actions">
        {cart.length > 0 && <Link className="button small-btn" to="/cart">Review cart</Link>}
        <button className="ghost small-btn" onClick={restart}>Plan something else</button>
      </div>
    </div>
  )
}

/* ---------------- composer, with the pigeon standing next to it ---------------- */

function Composer({ started }: { started: boolean }) {
  const { send, busy, look } = useStore()
  const [text, setText] = useState('')
  const submit = () => {
    const t = text.trim()
    if (!t || busy) return
    setText('')
    send({ message: t })
  }
  return (
    <div className="composer-wrap">
      {/* Once the chat starts the pigeon flies down from the greeting and stands here. */}
      {started && <div className="dock" aria-hidden="true"><div id="pigeon-perch" /></div>}
      <form className="composer" onSubmit={(e) => { e.preventDefault(); submit() }}>
        <input value={text} onChange={(e) => setText(e.target.value)} placeholder={started ? `Message ${look.name}…` : 'A game, a dinner, a trip…'} aria-label={`Message ${look.name}`} />
        <button className="send" disabled={!text.trim() || busy} aria-label="Send">
          <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path d="M12 19V5M5 12l7-7 7 7" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" /></svg>
        </button>
      </form>
    </div>
  )
}
