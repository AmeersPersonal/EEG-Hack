import type { Turn, TurnInput } from './turns'
import type { Accounts, ChatReply, CheckoutSession, CheckoutStatus, Gap, Item, LavaEvent, Partner, Purchase, Shopper, Suggestion } from './types'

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
    // Spring answers errors as JSON: a problem detail ("detail") or its classic error body ("message").
    // Anything else (Vite's proxy error when the backend is down, or Spring's "No static resource"
    // 404 for a route that doesn't exist yet) means "not connected".
    const body = await res.json().catch(() => null)
    const reason = body?.detail ?? body?.message
    if (reason && !String(reason).startsWith('No static resource')) throw new BackendError(String(reason))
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

/**
 * GET /auth/login -> { authorizationUrl }. Opens Bilt's sign-in in a new tab; Bilt then calls the
 * backend's loopback callback, which says "you can close this tab". Returns false if it couldn't start.
 */
export async function login(): Promise<boolean> {
  const tab = window.open('', '_blank')
  try {
    const { authorizationUrl } = await request<{ authorizationUrl: string }>('/auth/login')
    if (tab) tab.location.href = authorizationUrl
    else window.location.href = authorizationUrl
    return true
  } catch {
    tab?.close()
    return false
  }
}

export async function logout(): Promise<void> {
  await fetch(`${BASE}/auth/logout`, { method: 'POST' }).catch(() => undefined)
}

/** GET /rewards -> points and spend per partner (in-memory demo ledger) */
export const rewards = () => request<Accounts>('/rewards')

/** GET /gaps -> what Bilt's APIs were missing (roadmap list for judges) */
export const gaps = () => request<Gap[]>('/gaps')

/** POST /turns -> the next Turn (a question with answer fields, an offer, or done). Throws BackendError with the reason. */
export const turn = (input: TurnInput) =>
  request<Turn>('/turns', { method: 'POST', body: JSON.stringify(input) })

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

// The backend only accepts checkout writes that carry this header (a simple CSRF guard).
const CONCIERGE = { 'X-Concierge': '1' }
const session = (id: string) => `/checkout/sessions/${encodeURIComponent(id)}`

/**
 * POST /checkout/sessions { items, redeemPoints } -> CheckoutSession (Checkout.createSession).
 * The backend records the cart and points, opens a Bilt staging session and returns the
 * Bilt-hosted checkout page link. No secret or card data reaches the browser.
 */
export const createCheckout = (items: Item[], redeemPoints: Partial<Record<Partner, number>> = {}) =>
  withFallback<CheckoutSession>(
    () => request('/checkout/sessions', { method: 'POST', headers: CONCIERGE, body: JSON.stringify({ items, redeemPoints }) }),
    () => ({ sessionId: 'sample-session', checkoutUrl: '', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString() }),
  )

/** GET /checkout/sessions/{id} -> CheckoutStatus (Checkout.refresh: asks Bilt, falls back to the local status) */
export const checkoutStatus = (sessionId: string) =>
  withFallback<CheckoutStatus>(
    () => request(session(sessionId)),
    () => ({ sessionId, status: 'OPEN', updatedAt: new Date().toISOString() }),
  )

/** GET /checkout/sessions/{id}/rewards -> Purchase: points earned and redeemed per partner */
export const purchase = (sessionId: string) => request<Purchase>(`${session(sessionId)}/rewards`)

/**
 * POST /checkout/sessions/{id}/simulate-payment -> CheckoutStatus. Staging stand-in for Bilt's
 * "completed" webhook; the backend refuses it (409) once a real webhook key is configured.
 */
export const simulatePayment = (sessionId: string) =>
  request<CheckoutStatus>(`${session(sessionId)}/simulate-payment`, { method: 'POST', headers: CONCIERGE })

const SAMPLE_EVENTS: LavaEvent[] = [
  { id: 'MOCK-KNICKS-1', name: 'Knicks vs Celtics', venue: 'Madison Square Garden', city: 'New York', date: '2026-12-19', perk: 'Free upgrade for season ticket holders', sample: true },
  { id: 'MOCK-HEAT-1', name: 'Heat vs Bulls', venue: 'Kaseya Center', city: 'Miami', date: '2026-12-20', perk: '$10 concession credit', sample: true },
  { id: 'MOCK-LAKERS-1', name: 'Lakers vs Suns', venue: 'Crypto.com Arena', city: 'Los Angeles', date: '2026-12-22', perk: 'Early entry', sample: true },
]

const SAMPLE_SUGGESTIONS: Suggestion[] = [
  { id: 'sample-1', name: 'Pre-game dinner near the arena', partner: 'BILT', reason: 'Popular with other shoppers', sample: true },
  { id: 'sample-2', name: 'Team scarf', partner: 'LAVA', reason: 'Popular with other shoppers', sample: true },
]
