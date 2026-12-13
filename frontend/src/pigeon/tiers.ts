// Concierge tiers. Account age decides how many pigeon skins are unlocked: `from` is days since the member joined.
// Bilt's APIs give no account-created date yet, so the app uses the day this browser first opened it (see store.tsx);
// Developer mode (Settings) can change that date or preview any tier. Skins are free and nothing is ever spent.

export type TierId = 'blue' | 'silver' | 'gold' | 'platinum'
export type Tier = { id: TierId; name: string; from: number }

export const TIERS: Tier[] = [
  { id: 'blue', name: 'Blue', from: 0 },
  { id: 'silver', name: 'Silver', from: 90 },
  { id: 'gold', name: 'Gold', from: 365 },
  { id: 'platinum', name: 'Platinum', from: 730 },
]

const rank = (id: TierId) => TIERS.findIndex((t) => t.id === id)
export const tierById = (id: TierId): Tier => TIERS[rank(id)]

/** The highest tier that this many days of membership reach. */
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

export const DAY_MS = 86_400_000
/** Whole days since an ISO date (0 for a bad or future date). */
export function ageDays(sinceIso: string, now = Date.now()): number {
  const t = Date.parse(sinceIso)
  return Number.isFinite(t) ? Math.max(0, Math.floor((now - t) / DAY_MS)) : 0
}
/** "3 days", "5 months", "2 years" */
export function formatAge(days: number): string {
  if (days < 60) return `${days} ${days === 1 ? 'day' : 'days'}`
  if (days < 730) { const m = Math.floor(days / 30); return `${m} months` }
  return `${Math.floor(days / 365)} years`
}
