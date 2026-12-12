import { useEffect, useRef, useState } from 'react'
import * as api from './api'
import type { CartItem, CheckoutSession, LavaEvent, Suggestion } from './types'

type Msg = { from: 'me' | 'concierge'; text: string }

export default function App() {
  const [online, setOnline] = useState<boolean | null>(null)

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

  useEffect(() => {
    api.health().then(setOnline)
    api.events().then(setEventList)
    loadPicks('basketball, dining')
  }, [])

  useEffect(() => logEnd.current?.scrollIntoView({ behavior: 'smooth' }), [messages])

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
    const res = await api.chat(conversationId, text)
    setConversationId(res.data.conversationId)
    setMessages((m) => [...m, { from: 'concierge', text: res.data.reply }])
    setSending(false)
  }

  const inCart = (id: string) => cart.some((c) => c.id === id)
  const toggle = (item: CartItem) =>
    setCart((c) => (inCart(item.id) ? c.filter((x) => x.id !== item.id) : [...c, item]))

  async function checkout() {
    setStatus(null)
    const res = await api.createCheckout()
    setSession(res)
    const s = await api.checkoutStatus(res.data.sessionId)
    setStatus(s.data.status)
  }

  return (
    <div className="app">
      <header className="top">
        <h1>Bilt Concierge</h1>
        <span className={`pill ${online ? 'ok' : 'off'}`}>
          {online === null ? 'Checking backend…' : online ? 'Backend connected' : 'Backend offline: showing sample data'}
        </span>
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
                    <button className="ghost" onClick={() => toggle({ id: e.id, name: e.name, partner: 'LAVA' })}>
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
                    <button className="ghost" onClick={() => toggle({ id: s.id, name: s.name, partner: s.partner })}>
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
                {cart.map((c) => <li key={c.id}><span>{c.name}</span><span className="muted">{c.partner}</span></li>)}
              </ul>
            )}
            <button className="primary" disabled={cart.length === 0} onClick={checkout}>Check out with Bilt</button>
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
