// Concierge tiers. Points decide how many pigeon skins are unlocked. Nothing costs points: they are never spent.
// "Points" here = the member's team points balance (simulated LAVA) + points earned through this app.
// The thresholds are demo values chosen so the four demo members land in different tiers.

export type TierId = 'blue' | 'silver' | 'gold' | 'platinum'
export type Tier = { id: TierId; name: string; from: number }

export const TIERS: Tier[] = [
  { id: 'blue', name: 'Blue', from: 0 },
  { id: 'silver', name: 'Silver', from: 2_500 },
  { id: 'gold', name: 'Gold', from: 10_000 },
  { id: 'platinum', name: 'Platinum', from: 25_000 },
]

const rank = (id: TierId) => TIERS.findIndex((t) => t.id === id)
export const tierById = (id: TierId): Tier => TIERS[rank(id)]

/** The highest tier that this many points reach. */
export function tierFor(points: number): Tier {
  return [...TIERS].reverse().find((t) => points >= t.from) ?? TIERS[0]
}

/** The next tier up and how far away it is (null at the top). */
export function nextTier(points: number): { tier: Tier; toGo: number } | null {
  const next = TIERS.find((t) => t.from > points)
  return next ? { tier: next, toGo: next.from - points } : null
}

/** Progress inside the current tier, 0 to 1 (1 at the top tier). */
export function progress(points: number): number {
  const cur = tierFor(points)
  const next = nextTier(points)
  return next ? (points - cur.from) / (next.tier.from - cur.from) : 1
}

export const isUnlocked = (skinTier: TierId, memberTier: TierId) => rank(skinTier) <= rank(memberTier)
