import type { Accounts, ChatReply, CheckoutSession, CheckoutStatus, Gap, LavaEvent, Purchase, Shopper, Suggestion } from './types'

// All calls go to /api/*, which Vite proxies to the Spring backend in dev.
// When an endpoint is missing or the backend is down, each call falls back to
// clearly labelled sample data so the UI still works for a demo.
const BASE = import.meta.env.VITE_API_BASE ?? '/api'

/** live: real backend data. error: the backend answered but refused (its reason is shown, not sample data). */
export type Result<T> = { data: T; live: boolean; error?: string }

/** Thrown when the backend is reachable but answers with an error (e.g. 503 "Check GEMINI_API_KEY"). */
export class BackendError extends Error {}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${path}`, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
  })
  if (!res.ok) {
    // Spring errors are JSON with a "message". Anything else (Vite's proxy error when the
    // backend is down, or Spring's "No static resource" 404 for a route that doesn't exist yet)
    // means "not connected".
    const body = await res.json().catch(() => null)
    if (body?.message && !String(body.message).startsWith('No static resource')) throw new BackendError(body.message)
    throw new Error(`${res.status} ${res.statusText}`)
  }
  return res.json() as Promise<T>
}

async function withFallback<T>(call: () => Promise<T>, fallback: () => T): Promise<Result<T>> {
  try {
    return { data: await call(), live: true }
  } catch (e) {
    if (e instanceof BackendError) return { data: fallback(), live: false, error: e.message }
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

/** GET /auth/status -> { signedIn }. Sign-in itself is a full-page visit to /api/auth/login. */
export async function authStatus(): Promise<boolean | null> {
  try {
    const res = await fetch(`${BASE}/auth/status`)
    return res.ok ? ((await res.json()) as { signedIn: boolean }).signedIn : null
  } catch {
    return null
  }
}

export const loginUrl = `${BASE}/auth/login`

export async function logout(): Promise<void> {
  await fetch(`${BASE}/auth/logout`, { method: 'POST' }).catch(() => undefined)
}

/** POST /checkout/session/{id}/items { items } -> Purchase (Checkout.addItems): puts the cart on the session. */
export const addItems = (sessionId: string, items: { partner: string; description: string; amountCents: number }[]) =>
  request<Purchase>(`/checkout/session/${encodeURIComponent(sessionId)}/items`, {
    method: 'POST',
    body: JSON.stringify({ items }),
  })

/** POST /checkout/session/{id}/cancel -> CheckoutStatus */
export const cancelCheckout = (sessionId: string) =>
  request<CheckoutStatus>(`/checkout/session/${encodeURIComponent(sessionId)}/cancel`, { method: 'POST' })

/** GET /rewards -> points and spend per partner (in-memory demo ledger) */
export const rewards = () => request<Accounts>('/rewards')

/** GET /gaps -> what Bilt's APIs were missing (roadmap list for judges) */
export const gaps = () => request<Gap[]>('/gaps')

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
