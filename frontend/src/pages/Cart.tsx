import { Link, navigate } from '../router'
import { dollars, useStore } from '../store'
import { isPriced, PROGRAM_NAME, summarize } from './totals'

export default function Cart() {
  const { cart, remove, clearCart } = useStore()
  const t = summarize(cart)

  if (cart.length === 0) {
    return (
      <section className="card empty">
        <h2>Your cart is empty</h2>
        <p className="muted">Ask the concierge and it will bring you offers.</p>
        <div className="row center"><Link className="button" to="/">Back to the concierge</Link></div>
      </section>
    )
  }

  return (
    <div className="two wide-left">
      <section className="card">
        <div className="head"><h2>Cart ({cart.length})</h2><button type="button" className="link" onClick={() => { if (window.confirm('Remove everything from your cart?')) clearCart() }}>Clear</button></div>
        <ul className="list">
          {cart.map((c) => (
            <li key={c.id}>
              <div className="grow">
                <strong>{c.name}</strong>
                <span className="muted"><span className={`partner ${c.partner.toLowerCase()}`}>{c.partner}</span>{c.earn && <span className="tag"> earns {c.earn.program === 'LAVA' ? 'team points' : 'Bilt Points'} at a dining partner</span>}</span>
              </div>
              <div className="buy">
                <span className="price">{!isPriced(c) ? <span className="muted">No price yet</span> : dollars(c.priceCents)}</span>
                <button className="ghost" onClick={() => remove(c.id)} aria-label={`Remove ${c.name}`}>Remove</button>
              </div>
            </li>
          ))}
        </ul>
      </section>
      <aside className="card summary">
        <h2>Summary</h2>
        <dl>
          {t.partners.map((p) => <div key={p.partner}><dt>{p.partner} items</dt><dd>{dollars(p.cents)}</dd></div>)}
          <div className="total"><dt>Total</dt><dd>{dollars(t.cents)}</dd></div>
          {t.partners.map((p) => <div key={`${p.partner}-pts`}><dt>{PROGRAM_NAME[p.partner]} you'll earn</dt><dd className="perk">≈ {p.points.toLocaleString()}</dd></div>)}
        </dl>
        {cart.some((c) => !isPriced(c)) && <p role="alert">Items without a price stay in your cart and are not charged.</p>}
        <button disabled={t.blocked} className="primary" onClick={() => navigate('/checkout')}>Continue to checkout</button>
        <p className="muted small">You'll pay in Bilt Checkout. This app never sees your card.</p>
      </aside>
    </div>
  )
}
