import { payable } from '../turns'
import type { CartItem, Partner } from '../types'

// Estimates only; the backend's Rewards numbers win at checkout.
// Items without a price stay in the cart but are not part of any total or payment.
// Bilt Points and LAVA points are separate programs: they are never added together or converted.
export const isPriced = (c: CartItem) => !c.priceMissing && payable(c.priceCents)

/** Display name of each program's points. */
export const PROGRAM_NAME: Record<Partner, string> = { BILT: 'Bilt Points', LAVA: 'LAVA points' }

/** Checkout earn rate per program (backend rewards.bilt / rewards.lava .points-per-dollar, both 1). */
export const POINTS_PER_DOLLAR: Record<Partner, number> = { BILT: 1, LAVA: 1 }

/** Points one program earns on its own items, the same way as Rewards.java: floor(cents x rate / 100). */
export const pointsFor = (partner: Partner, cents: number) => Math.floor(Math.max(0, cents) * POINTS_PER_DOLLAR[partner] / 100)

export function summarize(items: CartItem[]) {
  const cart = items.filter(isPriced)
  const by = new Map<Partner, number>()
  for (const c of cart) by.set(c.partner, (by.get(c.partner) ?? 0) + c.priceCents)
  const cents = cart.reduce((s, c) => s + c.priceCents, 0)
  return {
    blocked: cart.length === 0,
    cents,
    /** One entry per program in the cart, each with its own points estimate. */
    partners: [...by.entries()].map(([partner, cents]) => ({ partner, cents, points: pointsFor(partner, cents) })),
  }
}
