import { useEffect, useRef, useState } from 'react'
import * as api from './api'
import type { CartItem, CheckoutSession, LavaEvent, Purchase, Suggestion } from './types'

type Msg = { from: 'me' | 'concierge' | 'error'; text: string }

// Demo prices until the catalog carries real ones.
const EVENT_PRICE = 12000
const PICK_PRICE = 3500
const dollars = (cents: number) => `$${(cents / 100).toFixed(2)}`

export default function App() {
  const [online, setOnline] = useState<boolean | null>(null)
  const [signedIn, setSignedIn] = useState<boolean | null>(null)

  // chat
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [messages, setMessages] = useState<Msg[]>([
    { from: 'concierge', text: 'Hi! Tell me what you are planning: a game, a trip, a night out.' },
  ])
  const [draft, setDraft] = useState('')
  const [sending, setSending] = useState(false)
  const logEnd = useRef<HTMLDivElement>(null)

  // data
  const [eventList, setEventList] = useState<api.Result<LavaEvent[]> | null>(null)
  const [picks, setPicks] = useState<api.Result<Suggestion[]> | null>(null)
  const [interests, setInterests] = useState('basketball, dining')

  // cart + checkout
  const [cart, setCart] = useState<CartItem[]>([])
  const [session, setSession] = useState<api.Result<CheckoutSession> | null>(null)
  const [status, setStatus] = useState<string | null>(null)
  const [purchase, setPurchase] = useState<Purchase | null>(null)
  const [checkoutError, setCheckoutError] = useState<string | null>(null)

  useEffect(() => {
    api.health().then(setOnline)
    api.authStatus().then(setSignedIn)
    api.events().then(setEventList)
    loadPicks('basketball, dining')
  }, [])

  useEffect(() => {
    logEnd.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages])

  function loadPicks(text: string) {
    const preferences = text.split(',').map((s) => s.trim()).filter(Boolean)
    api.suggestions({ preferences, bought: cart.map((c) => c.id) }).then(setPicks)
  }

  async function send() {
    const text = draft.trim()
    if (!text || sending) return
    setDraft('')
    setMessages((m) => [...m, { from: 'me', text }])
    setSending(true)
    let res = await api.chat(conversationId, text)
    if (res.error?.startsWith('Unknown conversation')) {
      // The backend restarted or the member changed; start a fresh conversation.
      res = await api.chat(null, text)
    }
    if (res.error) {
      setMessages((m) => [...m, { from: 'error', text: res.error! }])
    } else {
      if (res.live) setConversationId(res.data.conversationId)
      setMessages((m) => [...m, { from: 'concierge', text: res.data.reply }])
    }
    setSending(false)
  }

  const inCart = (id: string) => cart.some((c) => c.id === id)
  const toggle = (item: CartItem) =>
    setCart((c) => (inCart(item.id) ? c.filter((x) => x.id !== item.id) : [...c, item]))

  async function checkout() {
    setStatus(null)
    setPurchase(null)
    setCheckoutError(null)
    const res = await api.createCheckout()
    if (res.error) {
      setSession(null)
      setCheckoutError(res.error)
      return
    }
    setSession(res)
    if (res.live) {
      try {
        setPurchase(await api.addItems(res.data.sessionId,
          cart.map((c) => ({ partner: c.partner, description: c.name, amountCents: c.priceCents }))))
      } catch (e) {
        setCheckoutError(e instanceof Error ? e.message : String(e))
      }
    }
    const s = await api.checkoutStatus(res.data.sessionId)
    setStatus(s.data.status)
  }

  const total = cart.reduce((sum, c) => sum + c.priceCents, 0)

  return (
    <div className="app">
      <header className="top">
        <h1>Bilt Concierge</h1>
        <div className="status">
          {online && (signedIn
            ? <button className="ghost" onClick={() => api.logout().then(() => setSignedIn(false))}>Bilt connected · Sign out</button>
            : <a className="button ghost" href={api.loginUrl}>Sign in with Bilt</a>)}
          <span className={`pill ${online ? 'ok' : 'off'}`}>
            {online === null ? 'Checking backend…' : online ? 'Backend connected' : 'Backend offline: showing sample data'}
          </span>
        </div>
      </header>

      <main className="grid">
        <section className="card chat">
          <h2>Concierge</h2>
          <div className="log">
            {messages.map((m, i) => (
              <p key={i} className={`msg ${m.from}`}>{m.text}</p>
            ))}
            {sending && <p className="msg concierge muted">Thinking…</p>}
            <div ref={logEnd} />
          </div>
          <form className="row" onSubmit={(e) => { e.preventDefault(); send() }}>
            <input value={draft} onChange={(e) => setDraft(e.target.value)} placeholder="Taking my brother to the Knicks game Saturday…" aria-label="Message the concierge" />
            <button disabled={!draft.trim() || sending}>Send</button>
          </form>
        </section>

        <div className="side">
          <section className="card">
            <h2>Events {eventList && !eventList.live && <small>sample</small>}</h2>
            {!eventList ? <p className="muted">Loading…</p> : (
              <ul className="list">
                {eventList.data.map((e) => (
                  <li key={e.id}>
                    <div>
                      <strong>{e.name}</strong>
                      <span className="muted">{e.venue} · {e.city} · {e.date}</span>
                      <span className="perk">{e.perk}</span>
                    </div>
                    <button className="ghost" onClick={() => toggle({ id: e.id, name: e.name, partner: 'LAVA', priceCents: EVENT_PRICE })}>
                      {inCart(e.id) ? 'Remove' : 'Add'}
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="card">
            <h2>Picked for you {picks && !picks.live && <small>sample</small>}</h2>
            <form className="row" onSubmit={(e) => { e.preventDefault(); loadPicks(interests) }}>
              <input value={interests} onChange={(e) => setInterests(e.target.value)} aria-label="Your interests, comma separated" />
              <button className="ghost">Refresh</button>
            </form>
            {!picks ? <p className="muted">Loading…</p> : picks.data.length === 0 ? <p className="muted">No suggestions yet.</p> : (
              <ul className="list">
                {picks.data.map((s) => (
                  <li key={s.id}>
                    <div>
                      <strong>{s.name}</strong>
                      <span className="muted">{s.partner} · {s.reason}</span>
                    </div>
                    <button className="ghost" onClick={() => toggle({ id: s.id, name: s.name, partner: s.partner, priceCents: PICK_PRICE })}>
                      {inCart(s.id) ? 'Remove' : 'Add'}
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="card">
            <h2>Cart ({cart.length})</h2>
            {cart.length === 0 ? <p className="muted">Add events or picks to your cart.</p> : (
              <ul className="list compact">
                {cart.map((c) => <li key={c.id}><span>{c.name}</span><span className="muted">{c.partner} · {dollars(c.priceCents)}</span></li>)}
                <li><strong>Total</strong><strong>{dollars(total)}</strong></li>
              </ul>
            )}
            <button className="primary" disabled={cart.length === 0} onClick={checkout}>Check out with Bilt</button>
            {checkoutError && <p className="error small">{checkoutError}</p>}
            {purchase && (
              <p className="perk small">
                Points to earn: {Object.entries(purchase.shares).filter(([, s]) => s && s.subtotalCents > 0)
                  .map(([p, s]) => `${s!.pointsEarned} ${p}`).join(' · ')}
              </p>
            )}
            {session && (
              <p className="muted small">
                Session {session.data.sessionId}{!session.live && ' (sample)'} · status {status ?? '…'} · expires {new Date(session.data.expiresAt).toLocaleTimeString()}
              </p>
            )}
          </section>
        </div>
      </main>
    </div>
  )
}
