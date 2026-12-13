import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link, navigate } from '../router'
import { dollars, useStore } from '../store'
import type { CartItem, CheckoutSession, Partner, Purchase } from '../types'
import { isPriced, pointsFor, PROGRAM_NAME, summarize } from './totals'

// Three steps: review -> pay in Bilt Checkout -> done.
// mode: 'live' = real Bilt staging session from the backend (pay on Bilt's hosted page);
// 'sample' = backend offline; 'demo' = backend up but checkout not configured, so we preview
// the flow locally (clearly labelled, no session, no money).
type Mode = 'live' | 'sample' | 'demo'
type Flow = { session: CheckoutSession; mode: Mode; items: CartItem[]; purchase: Purchase | null; status?: string }
type Step = 'review' | 'pay' | 'done'

const FLOW_KEY = 'bilt-concierge-checkout'
// Demo rates (backend rewards.cents-per-point) and the least Bilt-item total that Bilt Points can be used on.
const CENTS_PER_POINT = 1
const BILT_POINTS_MIN_CENTS = 1001
const FINAL = ['COMPLETED', 'CANCELLED', 'EXPIRED', 'REVERSED']

function loadFlow(): Flow | null {
  try {
    const raw = sessionStorage.getItem(FLOW_KEY)
    return raw ? (JSON.parse(raw) as Flow) : null
  } catch {
    return null
  }
}

/** The checkout still waiting for payment. A finished one is over: the next visit reviews the cart. */
function openFlow(): Flow | null {
  const flow = loadFlow()
  return flow && !FINAL.includes(flow.status ?? 'OPEN') ? flow : null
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
  const { cart, remove } = useStore()
  const [flow, setFlowState] = useState<Flow | null>(openFlow)
  const [status, setStatus] = useState<string>(flow?.status ?? 'OPEN')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [now, setNow] = useState(Date.now())
  const [redeem, setRedeem] = useState<Partial<Record<Partner, number>>>({})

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

  // Keep the status with the flow, so leaving the page doesn't turn a paid order back into an open one.
  useEffect(() => {
    if (flow) saveFlow({ ...flow, status })
  }, [flow, status])

  // Paid: take what was paid for out of the cart (anything added since stays)
  // and re-read the points the backend booked for this session.
  useEffect(() => {
    if (status !== 'COMPLETED') return
    flow?.items.forEach((c) => remove(c.id))
    if (flow?.mode === 'live') {
      api.purchase(flow.session.sessionId).then((p) => setFlow({ ...flow, purchase: p }), () => undefined)
    }
  }, [status])

  async function start(demo = false) {
    if (t.blocked || busy) return // a second click while the first is still creating the session
    setBusy(true)
    setError(null)
    const items = cart.filter(isPriced)
    if (demo) {
      setFlow({ mode: 'demo', items, purchase: null,
        session: { sessionId: 'demo-' + Math.random().toString(36).slice(2, 8), checkoutUrl: '', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString() } })
      setStatus('OPEN')
      setBusy(false)
      return
    }
    // The backend takes one dining earn tag per session: use the first tagged item.
    const earn = items.find((c) => c.earn)?.earn
    const res = await api.createCheckout(items.map((c) => ({ partner: c.partner, description: c.name, amountCents: c.priceCents })), redeem, earn)
    if (res.error) {
      setError(res.error)
      setBusy(false)
      return
    }
    let purchase: Purchase | null = null
    if (res.live) {
      purchase = await api.purchase(res.data.sessionId).catch(() => null)
      if (res.data.checkoutUrl) {
        const tab = window.open(res.data.checkoutUrl, '_blank') // not 'noopener' here: that makes open() return null even on success
        if (tab) tab.opener = null
        else setError('Your browser blocked the Bilt tab. Use the Open Bilt Checkout link below.')
      }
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

  // The open session holds the cart as it was; say so if the cart has changed since.
  const key = (list: CartItem[]) => JSON.stringify(list.filter(isPriced).map((c) => [c.id, c.priceCents]).sort())
  const cartChanged = step === 'pay' && flow !== null && key(flow.items) !== key(cart)

  function startOver() {
    setFlow(null)
    setStatus('OPEN')
    setError(null)
  }

  const items = flow?.items ?? cart.filter(isPriced)
  const t = summarize(items)
  const unpriced = cart.filter((c) => !isPriced(c))
  const subtotal = (p: Partner) => cart.filter((c) => c.partner === p).reduce((s, c) => s + c.priceCents, 0)
  const redeemError = (p: Partner) => {
    const n = redeem[p] ?? 0
    if (n <= 0) return null
    if (p === 'BILT' && subtotal(p) < BILT_POINTS_MIN_CENTS) return `Bilt Points need at least ${dollars(BILT_POINTS_MIN_CENTS)} of Bilt items.`
    if (n * CENTS_PER_POINT > subtotal(p)) return `That is more than the ${p} items cost.`
    return null
  }
  const blocked = (['BILT', 'LAVA'] as Partner[]).some((p) => redeemError(p) != null)
  const redeemedCents = (['BILT', 'LAVA'] as Partner[]).reduce((s, p) => s + (redeemError(p) ? 0 : (redeem[p] ?? 0) * CENTS_PER_POINT), 0)
  // Each program earns on its own items only; the two are never added together.
  const earned = earnedByProgram(flow, t.partners, (p) => (redeemError(p) ? 0 : (redeem[p] ?? 0) * CENTS_PER_POINT))

  if (step === 'review' && cart.length > 0 && t.blocked) {
    return (
      <section className="card empty">
        <h2>Nothing here has a price yet</h2>
        <p>There is nothing to pay for. These items stay in your cart.</p>
        <Link className="button" to="/cart">Back to cart</Link>
      </section>
    )
  }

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
              {unpriced.length > 0 && (
                <div className="notice">
                  <strong>{unpriced.length === 1 ? 'One item has' : `${unpriced.length} items have`} no price yet.</strong>
                  <p className="muted small">Not charged: {unpriced.map((c) => c.name).join(', ')}. {unpriced.length === 1 ? 'It stays' : 'They stay'} in your cart.</p>
                </div>
              )}
              <Points partners={(['BILT', 'LAVA'] as Partner[]).filter((p) => subtotal(p) > 0)} redeem={redeem} setRedeem={setRedeem} subtotal={subtotal} error={redeemError} />
              {error && (
                <div className="notice">
                  <strong>Bilt Checkout isn't available right now.</strong>
                  <p>{error}</p>
                  <p className="muted small">Set the staging keys in <code>backend/.env</code> (see <code>.env.example</code>), or preview the flow without Bilt.</p>
                  <button className="ghost" onClick={() => start(true)}>Preview checkout (no payment)</button>
                </div>
              )}
              <div className="row end">
                <Link className="button ghost" to="/cart">Back to cart</Link>
                <button onClick={() => start()} disabled={busy || blocked}>{busy ? 'Opening Bilt Checkout…' : 'Pay with Bilt'}</button>
              </div>
            </>
          )}

          {step === 'pay' && flow && (
            <>
              <h2>Pay with Bilt {flow.mode !== 'live' && <small className="tag">preview</small>}</h2>
              {cartChanged && (
                <div className="notice">
                  <strong>Your cart changed since this checkout was opened.</strong>
                  <p className="muted small">This payment still has the earlier items. Close its Bilt tab before starting again.</p>
                  <button className="ghost" onClick={startOver} disabled={busy}>Check out the current cart</button>
                </div>
              )}
              <div className="bilt-frame">
                <strong>Bilt Checkout</strong>
                <p className="muted">
                  {flow.mode === 'live'
                    ? "Bilt's checkout opened in a new tab. Pay there; this page updates by itself."
                    : flow.mode === 'demo'
                      ? 'Preview only: no Bilt session was created and no money moves.'
                      : 'Backend offline: showing a preview.'}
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
                    {flow.mode === 'live' ? 'Confirm payment (staging)' : 'Confirm payment (preview)'}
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
                <p>Paid {dollars(t.cents)} with Bilt{flow.mode !== 'live' ? ' (preview)' : ''}. You earned {earned.map((e, i) => (
                  <span key={e.partner}>{i > 0 ? ' and ' : ''}<strong className="perk">{e.points.toLocaleString()} {PROGRAM_NAME[e.partner]}</strong></span>
                ))}.</p>
                {flow.purchase?.earn && <p className="muted small">Dining earn booked in {flow.purchase.earn.program === 'LAVA' ? 'your team points' : 'Bilt Points'} (see Account).</p>}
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
            {redeemedCents > 0 && !flow && <div><dt>Paid with points</dt><dd>−{dollars(redeemedCents)}</dd></div>}
            <div className="total"><dt>{redeemedCents > 0 && !flow ? 'To pay' : 'Total'}</dt><dd>{dollars(flow ? t.cents : t.cents - redeemedCents)}</dd></div>
            {earned.map((e) => (
              <div key={e.partner}><dt>{PROGRAM_NAME[e.partner]} to earn</dt><dd className="perk">{flow?.purchase ? '' : '≈ '}{e.points.toLocaleString()}</dd></div>
            ))}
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

/**
 * Points each program earns, kept separate (never summed or converted). After checkout the backend's
 * per-program numbers; before, the same formula as Rewards.java on (items - redeemed) for that program.
 */
function earnedByProgram(flow: Flow | null, partners: { partner: Partner; cents: number }[], redeemedCents: (p: Partner) => number) {
  return partners.map(({ partner, cents }) => {
    const share = flow?.purchase?.shares[partner]
    return { partner, points: share ? share.pointsEarned : pointsFor(partner, cents - redeemedCents(partner)) }
  })
}

function countdown(expiresAt: string, now: number) {
  const s = Math.max(0, Math.floor((new Date(expiresAt).getTime() - now) / 1000))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

function Points({ partners, redeem, setRedeem, subtotal, error }: {
  partners: Partner[]
  redeem: Partial<Record<Partner, number>>
  setRedeem: (r: Partial<Record<Partner, number>>) => void
  subtotal: (p: Partner) => number
  error: (p: Partner) => string | null
}) {
  if (partners.length === 0) return null
  return (
    <div className="field">
      <span className="label">Pay with points (optional)</span>
      {partners.map((p) => {
        const max = Math.floor(subtotal(p) / CENTS_PER_POINT)
        const problem = error(p)
        return (
          <div key={p} className="row">
            <label className="grow">
              <span className="muted small">{p === 'BILT' ? 'Bilt Points' : 'Team points'} · up to {max.toLocaleString()}</span>
              <input type="number" min={0} max={max} step={1} inputMode="numeric" value={redeem[p] ?? ''} placeholder="0"
                onChange={(e) => setRedeem({ ...redeem, [p]: e.target.value === '' ? 0 : Math.max(0, Math.floor(Number(e.target.value) || 0)) })} />
            </label>
            <button type="button" className="ghost" onClick={() => setRedeem({ ...redeem, [p]: p === 'BILT' && subtotal(p) < BILT_POINTS_MIN_CENTS ? 0 : max })}>Use all</button>
            {problem && <p className="error small">{problem}</p>}
          </div>
        )
      })}
      <p className="muted small">Each program pays only for its own items. Points held for an unfinished payment come back if it expires.</p>
    </div>
  )
}
