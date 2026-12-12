import type { ChatReply, CheckoutSession, CheckoutStatus, LavaEvent, Shopper, Suggestion } from './types'

// All calls go to /api/*, which Vite proxies to the Spring backend in dev.
// When an endpoint is missing or the backend is down, each call falls back to
// clearly labelled sample data so the UI still works for a demo.
const BASE = import.meta.env.VITE_API_BASE ?? '/api'

export type Result<T> = { data: T; live: boolean }

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${path}`, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
  })
  if (!res.ok) throw new Error(`${res.status} ${res.statusText}`)
  return res.json() as Promise<T>
}

async function withFallback<T>(call: () => Promise<T>, fallback: () => T): Promise<Result<T>> {
  try {
    return { data: await call(), live: true }
  } catch {
    return { data: fallback(), live: false }
  }
}

export async function health(): Promise<boolean> {
  try {
    const res = await fetch(`${BASE}/health`)
    return res.ok
  } catch {
    return false
  }
}

/** POST /chat { conversationId, message } -> ChatReply (ChatManager.chat) */
export const chat = (conversationId: string | null, message: string) =>
  withFallback<ChatReply>(
    () => request('/chat', { method: 'POST', body: JSON.stringify({ conversationId, message }) }),
    () => ({
      conversationId: conversationId ?? 'sample',
      reply: `(sample reply, backend not connected) Got it: "${message}". Once /chat is live I'll answer with your Bilt and LAVA data.`,
    }),
  )

/** GET /events -> LavaEvent[] (LavaConnector.events) */
export const events = () => withFallback<LavaEvent[]>(() => request('/events'), () => SAMPLE_EVENTS)

/** POST /suggestions Shopper -> Suggestion[] (ProductSuggestion.suggest) */
export const suggestions = (shopper: Shopper) =>
  withFallback<Suggestion[]>(
    () => request('/suggestions', { method: 'POST', body: JSON.stringify(shopper) }),
    () => SAMPLE_SUGGESTIONS,
  )

/** POST /checkout/session -> CheckoutSession (Checkout.createSession) */
export const createCheckout = () =>
  withFallback<CheckoutSession>(
    () => request('/checkout/session', { method: 'POST' }),
    () => ({ sessionId: 'sample-session', token: 'cst_sample', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString() }),
  )

/** GET /checkout/session/{id} -> CheckoutStatus (Checkout.status) */
export const checkoutStatus = (sessionId: string) =>
  withFallback<CheckoutStatus>(
    () => request(`/checkout/session/${encodeURIComponent(sessionId)}`),
    () => ({ sessionId, status: 'OPEN', updatedAt: new Date().toISOString() }),
  )

const SAMPLE_EVENTS: LavaEvent[] = [
  { id: 'MOCK-KNICKS-1', name: 'Knicks vs Celtics', venue: 'Madison Square Garden', city: 'New York', date: '2026-12-19', perk: 'Free upgrade for season ticket holders', sample: true },
  { id: 'MOCK-HEAT-1', name: 'Heat vs Bulls', venue: 'Kaseya Center', city: 'Miami', date: '2026-12-20', perk: '$10 concession credit', sample: true },
  { id: 'MOCK-LAKERS-1', name: 'Lakers vs Suns', venue: 'Crypto.com Arena', city: 'Los Angeles', date: '2026-12-22', perk: 'Early entry', sample: true },
]

const SAMPLE_SUGGESTIONS: Suggestion[] = [
  { id: 'sample-1', name: 'Pre-game dinner near the arena', partner: 'BILT', reason: 'Popular with other shoppers', sample: true },
  { id: 'sample-2', name: 'Team scarf', partner: 'LAVA', reason: 'Popular with other shoppers', sample: true },
]
