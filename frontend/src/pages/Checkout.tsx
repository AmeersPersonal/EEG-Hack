import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link, navigate } from '../router'
import { dollars, useStore } from '../store'
import type { CartItem, CheckoutSession, Purchase } from '../types'
import { summarize } from './totals'

// Three steps: review -> pay in Bilt Checkout -> done.
// mode: 'live' = real Bilt staging session from the backend (pay on Bilt's hosted page);
// 'sample' = backend offline; 'demo' = backend up but checkout not configured, so we preview
// the flow locally (clearly labelled, no session, no money).
type Mode = 'live' | 'sample' | 'demo'
type Flow = { session: CheckoutSession; mode: Mode; items: CartItem[]; purchase: Purchase | null }
type Step = 'review' | 'pay' | 'done'

const FLOW_KEY = 'bilt-concierge-checkout'
const FINAL = ['COMPLETED', 'CANCELLED', 'EXPIRED', 'REVERSED']

function loadFlow(): Flow | null {
  try {
    const raw = sessionStorage.getItem(FLOW_KEY)
    return raw ? (JSON.parse(raw) as Flow) : null
  } catch {
    return null
  }
}

function saveFlow(flow: Flow | null) {
  try {
    if (flow) sessionStorage.setItem(FLOW_KEY, JSON.stringify(flow))
    else sessionStorage.removeItem(FLOW_KEY)
  } catch {
    // storage unavailable: the flow just won't survive a refresh
  }
}

export default function Checkout() {
  const { cart, clearCart } = useStore()
  const [flow, setFlowState] = useState<Flow | null>(loadFlow)
  const [status, setStatus] = useState<string>('OPEN')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [now, setNow] = useState(Date.now())

  const setFlow = (f: Flow | null) => {
    saveFlow(f)
    setFlowState(f)
  }
  const step: Step = !flow ? 'review' : FINAL.includes(status) ? 'done' : 'pay'

  // Live sessions: poll the backend's local status (it learns the outcome from Bilt webhooks).
  useEffect(() => {
    if (!flow || flow.mode !== 'live' || FINAL.includes(status)) return
    const poll = () => api.checkoutStatus(flow.session.sessionId).then((r) => r.live && setStatus(r.data.status))
    poll()
    const timer = setInterval(poll, 4000)
    return () => clearInterval(timer)
  }, [flow, status])

  useEffect(() => {
    if (step !== 'pay') return
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [step])

  useEffect(() => {
    if (flow && step === 'pay' && new Date(flow.session.expiresAt).getTime() < now) setStatus('EXPIRED')
  }, [flow, step, now])

  // Paid: the order is done, so empty the cart right away (the flow keeps its own copy of the items)
  // and re-read the points the backend booked for this session.
  useEffect(() => {
    if (status !== 'COMPLETED') return
    clearCart()
    if (flow?.mode === 'live') {
      api.purchase(flow.session.sessionId).then((p) => setFlow({ ...flow, purchase: p }), () => undefined)
    }
  }, [status])

  async function start(demo = false) {
    setBusy(true)
    setError(null)
    const items = [...cart]
    if (demo) {
      setFlow({ mode: 'demo', items, purchase: null,
        session: { sessionId: 'demo-' + Math.random().toString(36).slice(2, 8), checkoutUrl: '', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString() } })
      setStatus('OPEN')
      setBusy(false)
      return
    }
    const res = await api.createCheckout(items.map((c) => ({ partner: c.partner, description: c.name, amountCents: c.priceCents })))
    if (res.error) {
      setError(res.error)
      setBusy(false)
      return
    }
    let purchase: Purchase | null = null
    if (res.live) {
      purchase = await api.purchase(res.data.sessionId).catch(() => null)
      if (res.data.checkoutUrl) window.open(res.data.checkoutUrl, '_blank', 'noopener')
    }
    setFlow({ session: res.data, mode: res.live ? 'live' : 'sample', items, purchase })
    setStatus('OPEN')
    setBusy(false)
  }

  // Live: the backend's stand-in for Bilt's "completed" webhook (refused once a webhook key is set).
  async function simulate() {
    if (!flow) return
    if (flow.mode !== 'live') {
      setStatus('COMPLETED')
      return
    }
    setBusy(true)
    setError(null)
    try {
      setStatus((await api.simulatePayment(flow.session.sessionId)).status)
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    }
    setBusy(false)
  }

  // There is no cancel call in the backend: an abandoned Bilt session simply expires.
  function abandon() {
    if (flow?.mode === 'live') {
      setFlow(null)
      setStatus('OPEN')
      navigate('/cart')
    } else {
      setStatus('CANCELLED')
    }
  }

  function finish(keepCart: boolean) {
    setFlow(null)
    setStatus('OPEN')
    setError(null)
    if (!keepCart) navigate('/')
  }

  const items = flow?.items ?? cart
  const t = summarize(items)

  if (step === 'review' && cart.length === 0) {
    return (
      <section className="card empty">
        <h2>Nothing to check out</h2>
        <p className="muted">Your cart is empty.</p>
        <div className="row center"><Link className="button" to="/">Back to the concierge</Link></div>
      </section>
    )
  }

  return (
    <div className="stack">
      <ol className="steps" aria-label="Checkout steps">
        {(['review', 'pay', 'done'] as Step[]).map((s, i) => (
          <li key={s} className={s === step ? 'on' : (['review', 'pay', 'done'].indexOf(step) > i ? 'past' : '')} aria-current={s === step ? 'step' : undefined}>
            <span>{i + 1}</span>{s === 'review' ? 'Review' : s === 'pay' ? 'Pay with Bilt' : 'Done'}
          </li>
        ))}
      </ol>

      <div className="two wide-left">
        <section className="card">
          {step === 'review' && (
            <>
              <h2>Review your order</h2>
              <ItemList items={items} />
              {error && (
                <div className="notice">
                  <strong>Bilt Checkout isn't available right now.</strong>
                  <p>{error}</p>
                  <p className="muted small">Set the staging keys in <code>backend/.env</code> (see <code>.env.example</code>), or preview the flow without Bilt.</p>
                  <button className="ghost" onClick={() => start(true)}>Preview checkout (demo, no payment)</button>
                </div>
              )}
              <div className="row end">
                <Link className="button ghost" to="/cart">Back to cart</Link>
                <button onClick={() => start()} disabled={busy}>{busy ? 'Opening Bilt Checkout…' : 'Pay with Bilt'}</button>
              </div>
            </>
          )}

          {step === 'pay' && flow && (
            <>
              <h2>Pay with Bilt {flow.mode !== 'live' && <small className="tag">{flow.mode === 'demo' ? 'demo' : 'sample'}</small>}</h2>
              <div className="bilt-frame">
                <strong>Bilt Checkout</strong>
                <p className="muted">
                  {flow.mode === 'live'
                    ? "Bilt's checkout opened in a new tab. Pay there; this page updates by itself."
                    : flow.mode === 'demo'
                      ? 'Demo only: no Bilt session was created and no money moves.'
                      : 'Backend offline: this is sample data.'}
                </p>
                {flow.mode === 'live' && flow.session.checkoutUrl && (
                  <a className="button" href={flow.session.checkoutUrl} target="_blank" rel="noopener noreferrer">Open Bilt Checkout ↗</a>
                )}
                <dl className="meta">
                  <div><dt>Session</dt><dd><code>{flow.session.sessionId}</code></dd></div>
                  <div><dt>Expires in</dt><dd>{countdown(flow.session.expiresAt, now)}</dd></div>
                  <div><dt>Status</dt><dd><span className={`state ${status.toLowerCase()}`}>{status}</span></dd></div>
                </dl>
                <div>
                  <button className="ghost" onClick={simulate} disabled={busy}>
                    {flow.mode === 'live' ? 'Simulate payment (staging, no webhook yet)' : 'Simulate payment (demo)'}
                  </button>
                </div>
              </div>
              {error && <p className="error small">{error}</p>}
              <div className="row end">
                <button className="ghost" onClick={abandon} disabled={busy}>{flow.mode === 'live' ? 'Back to cart' : 'Cancel checkout'}</button>
              </div>
            </>
          )}

          {step === 'done' && flow && (
            status === 'COMPLETED' ? (
              <div className="done">
                <h2>You're all set 🎉</h2>
                <p>Paid {dollars(t.cents)} with Bilt{flow.mode !== 'live' ? ' (demo)' : ''}. You earned <strong className="perk">{points(flow, t.points).toLocaleString()} points</strong>.</p>
                <ItemList items={items} />
                <div className="row end"><button onClick={() => finish(false)}>Back to home</button></div>
              </div>
            ) : (
              <div className="done">
                <h2>Checkout {status.toLowerCase()}</h2>
                <p className="muted">Nothing was charged. Your cart is still here.</p>
                <div className="row end"><button onClick={() => finish(true)}>Try again</button></div>
              </div>
            )
          )}
        </section>

        <aside className="card summary">
          <h2>Order summary</h2>
          <dl>
            {t.partners.map((p) => <div key={p.partner}><dt>{p.partner} items</dt><dd>{dollars(p.cents)}</dd></div>)}
            <div className="total"><dt>Total</dt><dd>{dollars(t.cents)}</dd></div>
            <div><dt>Points to earn</dt><dd className="perk">{flow?.purchase ? '' : '≈ '}{points(flow, t.points).toLocaleString()}</dd></div>
          </dl>
          <p className="muted small">Secure: you pay on Bilt's own page. This app never sees your card or Bilt's keys.</p>
        </aside>
      </div>
    </div>
  )
}

function ItemList({ items }: { items: CartItem[] }) {
  return (
    <ul className="list compact">
      {items.map((c) => (
        <li key={c.id}><span>{c.name} <span className={`partner ${c.partner.toLowerCase()}`}>{c.partner}</span></span><span>{dollars(c.priceCents)}</span></li>
      ))}
    </ul>
  )
}

function points(flow: Flow | null, estimate: number) {
  if (!flow?.purchase) return estimate
  return Object.values(flow.purchase.shares).reduce((sum, s) => sum + (s?.pointsEarned ?? 0), 0)
}

function countdown(expiresAt: string, now: number) {
  const s = Math.max(0, Math.floor((new Date(expiresAt).getTime() - now) / 1000))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}
