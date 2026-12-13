import { payable } from '../turns'
import type { CartItem, Partner } from '../types'

// Estimate only (1 point per dollar, the backend default). The backend's Rewards numbers win at checkout.
export function summarize(cart: CartItem[]) {
  const by = new Map<Partner, number>()
  for (const c of cart) by.set(c.partner, (by.get(c.partner) ?? 0) + c.priceCents)
  const cents = cart.reduce((s, c) => s + c.priceCents, 0)
  return {
    blocked: cart.some(c => c.priceMissing || !payable(c.priceCents)),
    cents,
    points: Math.floor(cents / 100),
    partners: [...by.entries()].map(([partner, cents]) => ({ partner, cents })),
  }
}
