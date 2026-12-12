import { useStore, dollars } from '../store'
import type { CartItem, LavaEvent, Suggestion } from '../types'
import { EVENT_PRICE, PICK_PRICE } from '../store'

export function SampleTag({ show }: { show: boolean }) {
  return show ? <small className="tag">sample</small> : null
}

export function EventCard({ e }: { e: LavaEvent }) {
  const { inCart, toggle } = useStore()
  const item: CartItem = { id: e.id, name: e.name, partner: 'LAVA', priceCents: EVENT_PRICE }
  const date = new Date(e.date + 'T12:00:00')
  return (
    <article className="event">
      <div className="date" aria-hidden="true">
        <span>{date.toLocaleDateString(undefined, { month: 'short' })}</span>
        <strong>{date.getDate()}</strong>
      </div>
      <div className="grow">
        <strong>{e.name}</strong>
        <span className="muted">{e.venue} · {e.city}</span>
        <span className="perk">{e.perk}</span>
      </div>
      <div className="buy">
        <span className="price">{dollars(EVENT_PRICE)}</span>
        <button className={inCart(e.id) ? '' : 'ghost'} onClick={() => toggle(item)} aria-pressed={inCart(e.id)}>
          {inCart(e.id) ? 'In cart' : 'Add'}
        </button>
      </div>
    </article>
  )
}

export function PickRow({ s }: { s: Suggestion }) {
  const { inCart, toggle } = useStore()
  const item: CartItem = { id: s.id, name: s.name, partner: s.partner, priceCents: PICK_PRICE }
  return (
    <li>
      <div className="grow">
        <strong>{s.name}</strong>
        <span className="muted"><span className={`partner ${s.partner.toLowerCase()}`}>{s.partner}</span> {s.reason}</span>
      </div>
      <div className="buy">
        <span className="price">{dollars(PICK_PRICE)}</span>
        <button className={inCart(s.id) ? '' : 'ghost'} onClick={() => toggle(item)} aria-pressed={inCart(s.id)}>
          {inCart(s.id) ? 'In cart' : 'Add'}
        </button>
      </div>
    </li>
  )
}
