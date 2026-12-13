import Rich from '../Rich'
import Perch from '../Perch'
import { useEffect, useRef, useState } from 'react'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import { decisionFor, payable, PRICE_SOURCE_LABEL, readable } from '../turns'
import type { Entry, Field, Offer, Question, Turn } from '../turns'
import { PHONE, fitBird, useMedia, useViewportHeight } from '../useMedia'

// The concierge as a dialogue window with an NPC: the pigeon stands in the middle, says one thing at a
// time, and waits. Your answer sends the old card off the edge of the screen, the pigeon thinks, and the
// next card sweeps past him and stops on the other side. Once the concierge has found something, the
// stage turns into a plan: one column, grouped by category, each line yours to add or skip.
// Nothing is ever added without your OK. Everything it did is in Activity.

const STARTERS = ['Knicks game with my brother', 'Dinner before a game this weekend', 'Surprise me']

type Side = 'left' | 'right'
type Shown = { key: string; side: Side; turn: Turn; index: number; failed?: string }
type ConciergeIndex = { turn: Turn; index: number }

const CATEGORIES: [string, RegExp][] = [
  ['Dining', /\b(dinner|dining|restaurants?|brunch|lunch|bistro|cafe|café|pizza|steak|sushi|tavern|diner|food|drinks?)\b/i],
  ['Tickets & events', /\b(games?|tickets?|knicks|rangers|nets|liberty|yankees|mets|jets|giants|islanders|concerts?|shows?|festival|match|vs\.?|events?|tour)\b/i],
  ['Travel', /\b(flights?|hotel|stay|train|airline|airport|trip|travel|rental car)\b/i],
]
const CATEGORY_ORDER = ['Tickets & events', 'Dining', 'Travel', 'Extras']
const categoryOf = (o: Offer) => CATEGORIES.find(([, re]) => re.test(`${o.title} ${o.where ?? ''}`))?.[0] ?? 'Extras'

export default function Main() {
  const { entries, busy, restart, look, online, signedIn, signIn, presenter } = useStore()
  const started = entries.length > 0
  const concierge: ConciergeIndex[] = entries.flatMap((e, index) => (e.from === 'concierge' ? [{ turn: e.turn, index }] : []))
  const offers = concierge.filter((c) => c.turn.kind === 'offer' && c.turn.offer)
  const mode: 'hello' | 'talk' | 'plan' = !started ? 'hello' : offers.length ? 'plan' : 'talk'
  const last = entries[entries.length - 1]
  const lastTurn = concierge[concierge.length - 1]

  // The card on stage right now: none while the pigeon is thinking.
  let shown: Shown | null = null
  if (!busy) {
    if (!started) shown = { key: 'hello', side: 'right', turn: { conversationId: '', kind: 'question', say: '' }, index: -1 }
    else if (last?.from === 'error') shown = { key: `error-${entries.length}`, side: 'right', turn: { conversationId: '', kind: 'question', say: '' }, index: entries.length - 1, failed: last.text }
    else if (lastTurn && lastTurn.index === entries.length - 1) shown = { key: `turn-${lastTurn.index}`, side: 'right', turn: lastTurn.turn, index: lastTurn.index }
  }
  const leaving = useLeaving(shown)
  const phone = useMedia(PHONE)
  const vh = useViewportHeight()
  const perchSize = phone ? (mode === 'plan' ? 210 : 340) : fitBird(560, vh, mode === 'plan' ? 270 : 150)
  const tuck = phone && mode !== 'plan'
  const perchPeek = tuck ? 0.62 : phone ? 0.38 : 0 // waist-up only on phones; desktop shows the whole bird
  const slow = useSlow(busy)
  const announce = shown ? [shown.turn.say, shown.turn.question?.prompt, shown.failed].filter(Boolean).join(' ') : ''

  return (
    <div className={`stage mode-${mode}`}>
      <div className="stage-main">
        {started && <button type="button" className="ghost small-btn newplan" onClick={restart}>New plan</button>}

        <div className="stage-pigeon">
          {mode === 'plan' && shown && phone && (
            <div className="slot-plan pop" key={shown.key}><Dialogue shown={shown} entries={entries} plan /></div>
          )}
          <Perch size={perchSize} peek={perchPeek} tuck={tuck} />
          {busy && mode === 'plan' && (
            <p className="thinking pop" aria-hidden="true"><span /><span /><span /></p>
          )}
        </div>

        <div className="card-col">
          {mode === 'plan' ? (
            <Plan concierge={concierge} entries={entries} />
          ) : (
            <div className="card-wrap">
              {leaving && <div className={`slot ${leaving.side} out`} key={`out-${leaving.key}`} aria-hidden="true"><Dialogue shown={leaving} entries={entries} ghost /></div>}
              {shown && <div className={`slot ${shown.side} in`} key={shown.key} style={leaving ? { animationDelay: '.45s' } : undefined}><Dialogue shown={shown} entries={entries} /></div>}
              {busy && <p className="thinking pop" aria-hidden="true"><span /><span /><span /></p>}
              {busy && slow && <p className="still" role="status">Still working on it…</p>}
            </div>
          )}
          {mode === 'plan' && !phone ? (
            // His line sits right above the field, so a long one never moves the pigeon or the list.
            <div className="plan-dock">
              {shown && <div className="slot-plan dock-bubble pop" key={shown.key}><Dialogue shown={shown} entries={entries} plan /></div>}
              <Composer />
            </div>
          ) : <Composer />}
        </div>
      </div>

      {online && !signedIn && !presenter && (
        <p className="fineprint center">
          Planning for a sample member<span className="sim-label"> (simulated data)</span>. <button type="button" className="link" onClick={signIn}>Sign in with Bilt</button> to use your account.
        </p>
      )}
      <p className="sr-only" role="status" aria-live="polite">{busy ? `${look.name} is thinking` : announce}</p>
    </div>
  )
}

/** True once the pigeon has been thinking for more than 10 seconds, so a long wait is never silent. */
function useSlow(busy: boolean): boolean {
  const [slow, setSlow] = useState(false)
  useEffect(() => {
    if (!busy) { setSlow(false); return }
    const t = window.setTimeout(() => setSlow(true), 10_000)
    return () => window.clearTimeout(t)
  }, [busy])
  return slow
}

/**
 * Keeps the card that just left on stage for its exit animation. The "who just left" bookkeeping happens
 * during render (not in an effect), so the incoming card already knows to wait for the exit to finish.
 */
function useLeaving(shown: Shown | null): Shown | null {
  const [ghost, setGhost] = useState<Shown | null>(null)
  const [last, setLast] = useState<Shown | null>(shown)
  if (last?.key !== shown?.key) {
    setLast(shown)
    if (last) setGhost(last)
  }
  useEffect(() => {
    if (!ghost) return
    const t = window.setTimeout(() => setGhost(null), 520)
    return () => window.clearTimeout(t)
  }, [ghost])
  return ghost
}

/* ---------------- the card the pigeon "says" ---------------- */

function Dialogue({ shown, entries, plan = false, ghost = false }: { shown: Shown; entries: Entry[]; plan?: boolean; ghost?: boolean }) {
  const { busy, look, retry } = useStore()
  const { turn } = shown
  const live = !ghost && !busy && shown.index === entries.length - 1

  if (shown.key === 'hello') {
    return (
      <div className="dialogue hello">
        <p className="eyebrow">Hi, I'm {look.name} · your Bilt concierge</p>
        <h1 className="hello-title">What are we planning?</h1>
        <HelloChips />
      </div>
    )
  }
  if (shown.failed != null) {
    const lastEntry = entries.at(-1)
    const canRetry = (lastEntry?.from === 'error' && lastEntry.input != null) || (entries.length === 2 && entries[0].from === 'me')
    const text = readable(shown.failed)
    return (
      <div className="dialogue error-card" role="alert">
        <p className="say">{text}</p>
        {canRetry && !ghost && <div className="actions"><button type="button" className="small-btn" onClick={retry} disabled={busy}>Try again</button></div>}
      </div>
    )
  }
  // The longer his line, the smaller it is set, so it stays a short bubble.
  const len = (turn.say?.length ?? 0) + (turn.question?.prompt?.length ?? 0)
  const fit = len > 520 ? ' len-xl' : len > 320 ? ' len-l' : len > 180 ? ' len-m' : ''
  return (
    <div className={`dialogue${fit}`}>
      {turn.kind === 'question' && !plan && <p className="step">Question {entries.slice(0, shown.index + 1).filter((e) => e.from === 'concierge' && e.turn.kind === 'question').length}</p>}
      {turn.say && <div className="say"><Rich text={turn.say} /></div>}
      {turn.kind === 'question' && turn.question?.prompt && turn.question.prompt !== turn.say && <p className="ask">{turn.question.prompt}</p>}
      {turn.kind === 'question' && turn.question && <Reply question={turn.question} locked={!live} />}
      {turn.kind === 'done' && live && !plan && <Done turn={turn} />}
    </div>
  )
}

function HelloChips() {
  const { send, busy } = useStore()
  return (
    <div className="chips">
      {STARTERS.map((s) => <button type="button" key={s} className="chip" onClick={() => send({ message: s })} disabled={busy}>{s}</button>)}
    </div>
  )
}

/* ---------------- the question's answer sheet ---------------- */

/** `locked` keeps the answer sheet on screen (so the card never shrinks) but makes it inert once it has been answered or while it is leaving. */
function Reply({ question, locked = false }: { question: Question; locked?: boolean }) {
  const { send, busy: working } = useStore()
  const busy = working || locked
  const [answers, setAnswers] = useState<Record<string, string>>({})
  const set = (f: Field, v: string) => setAnswers((a) => ({ ...a, [f.label || f.id]: v }))
  const value = (f: Field) => answers[f.label || f.id] ?? ''
  const ready = Object.values(answers).some((v) => v.trim())
  const fields: Field[] = Array.isArray(question.fields) && question.fields.length && question.fields.every((f) => f?.id)
    ? question.fields
    : [{ id: 'answer', label: 'Your answer', type: 'text', placeholder: 'Your answer' }]
  const onlyChips = fields.length === 1 && fields[0].type === 'choice' && (fields[0].options?.length ?? 0) > 0
  const onlyFreeText = fields.length === 1 && fields[0].type === 'text' // the one input below already covers it

  if (onlyFreeText) return null
  return (
    <form className="sheet" onSubmit={(e) => { e.preventDefault(); if (ready) void send({ answers }) }}>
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
                      if (onlyChips) { set(f, o); return void send({ answers: { [f.label || f.id]: o } }) } // one tap answers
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
      {!onlyChips && <div className="actions"><button type="submit" className="small-btn" disabled={!ready || busy}>Continue</button></div>}
    </form>
  )
}

/* ---------------- the plan: one column, grouped, never a shop window ---------------- */

function Plan({ concierge, entries }: { concierge: ConciergeIndex[]; entries: Entry[] }) {
  const { busy, cart } = useStore()
  const rows = concierge.flatMap((c) => (c.turn.kind === 'offer' && c.turn.offer ? [{ offer: c.turn.offer, index: c.index, outcome: decisionFor(entries, c.index, c.turn.offer.title) }] : []))
  const lastOpen = [...rows].reverse().find((r) => r.outcome == null)?.index // the one offer still waiting for an answer
  const groups = CATEGORY_ORDER.map((name) => ({ name, rows: rows.filter((r) => categoryOf(r.offer) === name) })).filter((g) => g.rows.length)
  const added = rows.filter((r) => r.outcome === 'added')
  const total = added.reduce((sum, r) => sum + (payable(r.offer.priceCents) ? r.offer.priceCents : 0), 0)
  const done = concierge[concierge.length - 1]?.turn.kind === 'done'

  return (
    <section className="plan pop" aria-label="Your plan">
      <header className="plan-head">
        <h2>Your plan</h2>
        <p className="muted">{added.length ? `${added.length} added · ${dollars(total)}` : 'Nothing added yet. You decide each line.'}</p>
      </header>
      {groups.map((g) => (
        <div className="plan-cat" key={g.name}>
          <h3 className="eyebrow">{g.name}</h3>
          <ul className="plan-list">
            {g.rows.map((r) => <PlanRow key={r.index} {...r} live={!busy && r.index === lastOpen} />)}
          </ul>
        </div>
      ))}
      {busy && <p className="plan-wait muted" role="status">Looking for the next thing…</p>}
      {done && !busy && <Done turn={concierge[concierge.length - 1].turn} cartCount={cart.length} />}
    </section>
  )
}

function PlanRow({ offer, outcome, live }: { offer: Offer; outcome: 'added' | 'skipped' | null; live: boolean }) {
  const { addOffer, skipOffer, busy } = useStore()
  const meta = [offer.when, offer.where].filter(Boolean).join(' · ')
  return (
    <li className={`plan-row pop ${outcome ?? ''} ${live ? 'live' : ''}`}>
      <span className="plan-mark" role="img" aria-label={outcome === 'added' ? 'Added' : outcome === 'skipped' ? 'Skipped' : 'Waiting for you'} />
      <div className="plan-body">
        <h4>{offer.title}</h4>
        {meta && <p className="meta">{meta}</p>}
        <div className={`plan-more ${outcome ? 'shut' : ''}`} aria-hidden={outcome ? true : undefined}>
          <div>
            {offer.perk && <p className="perkline">{offer.perk}</p>}
            <p className="why">{offer.reason}</p>
          </div>
        </div>
        <p className="plan-tags">
          <span className={`partner ${offer.partner.toLowerCase()}`}>{offer.partner}</span>
          {offer.simulated && <span className="tag sim-label">simulated</span>}
          {offer.priceSource === 'bilt' && <span className="tag live-label">Live</span>}
        </p>
      </div>
      <div className="plan-side">
        <p className="price">
          {payable(offer.priceCents) ? dollars(offer.priceCents) : <span className="muted">No price yet</span>}
          {offer.pointsCost != null && <span className="pts">{offer.pointsCost.toLocaleString()} {offer.pointsCurrency ?? 'points'}</span>}
        </p>
        {payable(offer.priceCents) && offer.priceSource && PRICE_SOURCE_LABEL[offer.priceSource] && (
          <p className={`muted small price-source ${offer.priceSource}${offer.priceSource === 'simulated' ? ' sim-label' : ''}`}>{PRICE_SOURCE_LABEL[offer.priceSource]}</p>
        )}
        {live && (
          <div className="actions">
            <button type="button" className="ghost small-btn" onClick={() => void skipOffer(offer)} disabled={busy} aria-label={`Skip ${offer.title}`}>Skip</button>
            <button type="button" className="small-btn" onClick={() => void addOffer(offer)} disabled={busy} aria-label={`Add ${offer.title}${payable(offer.priceCents) ? `, ${dollars(offer.priceCents)}` : ''}`}>Add</button>
          </div>
        )}
        {outcome && <span className="state">{outcome === 'added' ? 'Added to cart' : 'Skipped'}</span>}
        {!outcome && !live && <span className="state">{busy ? 'Waiting…' : 'Not decided'}</span>}
      </div>
    </li>
  )
}

function Done({ turn, cartCount }: { turn: Turn; cartCount?: number }) {
  const { cart } = useStore()
  const count = cartCount ?? cart.length
  return (
    <div className="sheet done">
      <p className="muted">{count ? `${count} in your cart. Nothing is charged until you check out.` : turn.say ? 'Nothing in your cart yet.' : ''}</p>
      <div className="actions">
        {count > 0 && <Link className="button ghost small-btn" to="/cart">Review cart</Link>}
        {count > 0 && <Link className="button small-btn" to="/checkout">Go to checkout</Link>}
      </div>
    </div>
  )
}

/* ---------------- the one input ---------------- */

function Composer() {
  const { send, busy, look, entries } = useStore()
  const [text, setText] = useState('')
  const input = useRef<HTMLInputElement>(null)
  // Ready to type the moment the pigeon has spoken.
  useEffect(() => { if (!busy && window.matchMedia('(pointer: fine)').matches) input.current?.focus({ preventScroll: true }) }, [busy, entries.length])
  const submit = () => {
    const t = text.trim()
    if (!t || busy) return
    setText('')
    void send({ message: t })
  }
  return (
    <div className="composer-wrap">
      <form className="composer" onSubmit={(e) => { e.preventDefault(); submit() }}>
        <input ref={input} value={text} onChange={(e) => setText(e.target.value)} placeholder={entries.length ? `Reply to ${look.name}…` : 'A game, a dinner, a trip…'} aria-label={`Message ${look.name}`} autoComplete="off" />
        <button className="send" disabled={!text.trim() || busy} aria-label="Send">
          <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path d="M12 19V5M5 12l7-7 7 7" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" /></svg>
        </button>
      </form>
    </div>
  )
}
