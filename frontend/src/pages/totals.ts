import { payable } from '../turns'
import type { CartItem, Partner } from '../types'

// Estimate only (1 point per dollar, the backend default). The backend's Rewards numbers win at checkout.
// Items without a price stay in the cart but are not part of any total or payment.
export const isPriced = (c: CartItem) => !c.priceMissing && payable(c.priceCents)

export function summarize(items: CartItem[]) {
  const cart = items.filter(isPriced)
  const by = new Map<Partner, number>()
  for (const c of cart) by.set(c.partner, (by.get(c.partner) ?? 0) + c.priceCents)
  const cents = cart.reduce((s, c) => s + c.priceCents, 0)
  return {
    blocked: cart.length === 0,
    cents,
    points: Math.floor(cents / 100),
    partners: [...by.entries()].map(([partner, cents]) => ({ partner, cents })),
  }
}
