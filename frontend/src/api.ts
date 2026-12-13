import type { Turn, TurnInput } from './turns'
import type { Accounts, ChatReply, CheckoutSession, CheckoutStatus, Earn, Envelope, GameDayPlan, Gap, Item, LavaEvent, Partner, PartnerEarnings, Purchase, Shopper, Suggestion, TeamPoints } from './types'

// All calls go to /api/*, which Vite proxies to the Spring backend in dev.
// When an endpoint is missing or the backend is down, each call falls back to
// clearly labelled sample data so the UI still works for a demo.
const BASE = import.meta.env.VITE_API_BASE ?? '/api'

/** live: real backend data. error: the backend answered but refused (its reason is shown, not sample data). */
export type Result<T> = { data: T; live: boolean; error?: string }

/** Thrown when the backend is reachable but answers with an error (e.g. 503 "Check ANTHROPIC_API_KEY"). */
export class BackendError extends Error {}

/** Plain words for the statuses the backend uses when it sends no reason of its own. */
function friendly(status: number): string | undefined {
  switch (status) {
    case 403: return 'This hosted app does not allow this action.'
    case 409: return 'That is not allowed right now (for example, missing consent).'
    case 429: return 'Too many requests. Try again in a moment.'
    case 502: return 'Bilt sent a reply we could not read. Try again.'
    case 503: return 'This part of the service is switched off or unavailable.'
    default: return undefined
  }
}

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
    const reason = body?.detail ?? body?.message ?? friendly(res.status)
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
 * backend's loopback callback, which says "you can close this tab". Returns null once started, else
 * the reason to show. The hosted and shared demos answer 403: they never allow sign-in.
 */
export async function login(): Promise<string | null> {
  const tab = window.open('', '_blank')
  try {
    const res = await fetch(`${BASE}/auth/login`)
    if (res.status === 403) {
      tab?.close()
      return "Bilt sign-in is off on this hosted app. It only works on the computer running the app."
    }
    if (!res.ok) throw new Error(res.statusText)
    const { authorizationUrl } = (await res.json()) as { authorizationUrl: string }
    if (tab) tab.location.href = authorizationUrl
    else window.location.href = authorizationUrl
    return null
  } catch {
    tab?.close()
    return "Couldn't start Bilt sign-in. Is the backend running?"
  }
}

/** True on the hosted demo when a presenter passcode is configured. */
export async function presenterMode(): Promise<boolean> {
  try {
    const res = await fetch(`${BASE}/auth/status`)
    return res.ok && ((await res.json()) as { presenter?: boolean }).presenter === true
  } catch {
    return false
  }
}

/** A presenter-only call on the hosted demo. Throws an Error whose message can be shown. */
export async function presenter<T>(path: string, passcode: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${path}`, {
    ...init,
    headers: { 'Content-Type': 'application/json', 'X-Demo-Passcode': passcode },
  })
  if (res.ok) return res.json() as Promise<T>
  const body = await res.json().catch(() => null)
  throw new Error(body?.detail ?? (res.status === 401 ? 'Wrong passcode.' : `Request failed (${res.status}).`))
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
      reply: `(offline reply, backend not connected) Got it: "${message}". Once /chat is live I'll answer with your Bilt and LAVA data.`,
    }),
  )

/**
 * POST /chat/stream { conversationId, message } -> newline-delimited JSON events:
 * {type:'delta', text} while the model writes, then {type:'done', conversationId, reply} or {type:'error', message}.
 * onDelta gets each piece as it arrives. Resolves with the final reply; throws BackendError with the reason.
 */
export async function chatStream(conversationId: string | null, message: string, onDelta: (text: string) => void, signal?: AbortSignal): Promise<ChatReply> {
  const res = await fetch(`${BASE}/chat/stream`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ conversationId, message }), signal })
  if (!res.ok || !res.body) {
    const body = await res.json().catch(() => null)
    throw new BackendError(String(body?.detail ?? body?.message ?? friendly(res.status) ?? `${res.status} ${res.statusText}`))
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let final: ChatReply | null = null
  const handle = (line: string) => {
    if (!line.trim()) return
    const ev = JSON.parse(line) as { type: string; text?: string; message?: string; conversationId?: string; reply?: string }
    if (ev.type === 'delta' && ev.text) onDelta(ev.text)
    else if (ev.type === 'error') throw new BackendError(ev.message || 'The concierge could not answer.')
    else if (ev.type === 'done') final = { conversationId: ev.conversationId ?? conversationId ?? '', reply: ev.reply ?? '' }
  }
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const lines = buffer.split('\n')
    buffer = lines.pop() ?? ''
    lines.forEach(handle)
  }
  handle(buffer)
  if (!final) throw new BackendError('The reply was cut off. Try again.')
  return final
}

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

/** The backend rejects decimals (even 5.0), so every amount is rounded to a whole number first. */
const wholeNumbers = (o: Partial<Record<Partner, number>>) =>
  Object.fromEntries(Object.entries(o).filter(([, v]) => (v ?? 0) > 0).map(([k, v]) => [k, Math.round(v!)]))

/**
 * POST /checkout/sessions { items, redeemPoints } -> CheckoutSession (Checkout.createSession).
 * The backend records the cart and points, opens a Bilt staging session and returns the
 * Bilt-hosted checkout page link. No secret or card data reaches the browser.
 */
export const createCheckout = (items: Item[], redeemPoints: Partial<Record<Partner, number>> = {}, earn?: Earn) =>
  withFallback<CheckoutSession>(
    () => request('/checkout/sessions', { method: 'POST', headers: CONCIERGE, body: JSON.stringify({ items: items.map((i) => ({ ...i, description: i.description.slice(0, 100), amountCents: Math.round(i.amountCents) })), redeemPoints: wholeNumbers(redeemPoints), ...(earn ? { earn } : {}) }) }),
    () => ({ sessionId: 'sample-session', checkoutUrl: '', expiresAt: new Date(Date.now() + 30 * 60_000).toISOString() }),
  )

/** GET /checkout/sessions/{id} -> CheckoutStatus (Checkout.refresh: asks Bilt, falls back to the local status) */
export const checkoutStatus = (sessionId: string) =>
  withFallback<CheckoutStatus>(
    () => request(session(sessionId)),
    () => ({ sessionId, status: 'OPEN', updatedAt: new Date().toISOString() }),
  )

/** GET /checkout/sessions/{id}/rewards -> Purchase: points earned and redeemed per partner, plus the dining earn tag if any */
export const purchase = (sessionId: string) => request<Purchase>(`${session(sessionId)}/rewards`)

/**
 * POST /checkout/sessions/{id}/simulate-payment -> CheckoutStatus. Staging stand-in for Bilt's
 * "completed" webhook; the backend refuses it (409) once a real webhook key is configured.
 */
export const simulatePayment = (sessionId: string) =>
  request<CheckoutStatus>(`${session(sessionId)}/simulate-payment`, { method: 'POST', headers: CONCIERGE })

// ---- LAVA account, check-in, sports, travel --------------------------------------------------------

export type ConsentScope = 'profile_only' | 'profile_and_checkins' | 'full'

/** POST /demo/links -> link a Bilt member to a LAVA fan with a consent scope (SIMULATED) */
export const linkAccounts = (biltMemberId: string, lavaFanId: string, consentScope: ConsentScope) =>
  request<Envelope>('/demo/links', { method: 'POST', headers: CONCIERGE, body: JSON.stringify({ biltMemberId, lavaFanId, consentScope }) })

/** POST /demo/fans/{id}/checkins { venue } -> check-in result with perks and points choice. Writes (demo only). */
export const checkIn = (fanId: string, venue: string) =>
  request<Envelope & { qualifying_offers?: { offer_id: string; title: string; description?: string }[]; total_checkins?: number }>(
    `/demo/fans/${encodeURIComponent(fanId)}/checkins`, { method: 'POST', headers: CONCIERGE, body: JSON.stringify({ venue }) })

/** GET /demo/teams/{team}/offers -> perks a team offers */
export const teamOffers = (team: string) =>
  request<Envelope & { offers: { offer_id: string; title: string; description?: string; min_tier?: string }[] }>(`/demo/teams/${encodeURIComponent(team)}/offers`)

export type Game = { id?: string; date?: string; start?: string; home?: string; away?: string; homeTeam?: string; awayTeam?: string; venue?: string; status?: string; [key: string]: unknown }

/** GET /sports/games?from&to&league&team -> public schedule (max 61 days) */
export const sportsGames = (q: { from?: string; to?: string; league?: string; team?: string }) => {
  const p = new URLSearchParams(Object.entries(q).filter(([, v]) => v) as [string, string][])
  return request<Game[]>(`/sports/games?${p}`)
}

/** GET /demo/fans/{id}/games -> the fan's team schedule (does not imply attendance) */
export const fanGames = (fanId: string) => request<Envelope & { games?: Game[] }>(`/demo/fans/${encodeURIComponent(fanId)}/games`)

export type Flight = { offerId: string; airline: string; cabin: string; fare: string; cashPrice: string; pointsRequired: number; bookingLink: string; legs: { origin: string; destination: string; departingAt: string; arrivingAt: string; flightNumbers: string[]; stops: number }[] }
export type Trip = { flights: { flights: Flight[]; truncated: boolean; moreOptionsLink: string | null }; events: LavaEvent[] }

/** POST /travel/flights (Bilt, live). Needs Bilt sign-in. */
export const searchFlights = (r: { origin: string; destination: string; departureDate: string; returnDate?: string; adults?: number; cabinClass?: string; offset?: number }) =>
  request<Trip>('/travel/flights', { method: 'POST', body: JSON.stringify(r) })

/** POST /travel/events/{id}/plan -> round trip around a LAVA event, with what else is on */
export const planTrip = (eventId: string, homeAirport?: string) =>
  request<Trip>(`/travel/events/${encodeURIComponent(eventId)}/plan`, { method: 'POST', body: JSON.stringify(homeAirport ? { homeAirport } : {}) })

// ---- LAVA demo data (simulated) and game day ----------------------------------------------------

/** The demo member the app shows when nobody is signed in (matches backend turns.demo-member). */
export const DEMO_MEMBER = import.meta.env.VITE_DEMO_MEMBER ?? 'BLT-1003'

/** GET /demo/members/{id}/fan -> the LAVA fan linked to a Bilt member (null when not linked or unknown) */
export async function linkedFan(memberId: string): Promise<string | null> {
  try {
    const r = await request<Envelope>(`/demo/members/${encodeURIComponent(memberId)}/fan`)
    return r.status === 'linked' ? String(r.lava_fan_id) : null
  } catch {
    return null
  }
}

/** GET /demo/fans/{id} -> the fan document (team, upcoming games, offers ...) */
export const fanProfile = (fanId: string) => request<Envelope & { team?: string; pass_id?: string; document?: { upcoming_games?: import('./types').UpcomingGame[]; fan_profile?: { tier?: string; seat_section?: string; last_seat?: string } } }>(`/demo/fans/${encodeURIComponent(fanId)}`)

/** GET /demo/fans/{id}/points -> team points balance and tier (SIMULATED) */
export const teamPoints = (fanId: string) => request<TeamPoints>(`/demo/fans/${encodeURIComponent(fanId)}/points`)

/** GET /demo/fans/{id}/partner-earnings -> what dining checkouts earned (SIMULATED) */
export const partnerEarnings = (fanId: string) => request<PartnerEarnings>(`/demo/fans/${encodeURIComponent(fanId)}/partner-earnings`)

/**
 * POST /gameday/{fanId}/plan { venue, partySize } -> GameDayPlan. Read only: books nothing, records no check-in.
 * Spends up to 4 of the member's Bilt calls, so call it on a button press, not on page load.
 */
export const gameDayPlan = (fanId: string, venue: string, partySize: number) =>
  request<GameDayPlan>(`/gameday/${encodeURIComponent(fanId)}/plan`, { method: 'POST', headers: CONCIERGE, body: JSON.stringify({ venue, partySize }) })

const SAMPLE_EVENTS: LavaEvent[] = [
  { id: 'MOCK-KNICKS-1', name: 'Knicks vs Celtics', venue: 'Madison Square Garden', city: 'New York', date: '2026-12-19', perk: 'Free upgrade for season ticket holders', sample: true },
  { id: 'MOCK-HEAT-1', name: 'Heat vs Bulls', venue: 'Kaseya Center', city: 'Miami', date: '2026-12-20', perk: '$10 concession credit', sample: true },
  { id: 'MOCK-LAKERS-1', name: 'Lakers vs Suns', venue: 'Crypto.com Arena', city: 'Los Angeles', date: '2026-12-22', perk: 'Early entry', sample: true },
]

const SAMPLE_SUGGESTIONS: Suggestion[] = [
  { id: 'sample-1', name: 'Pre-game dinner near the arena', partner: 'BILT', reason: 'Popular with other shoppers', sample: true },
  { id: 'sample-2', name: 'Team scarf', partner: 'LAVA', reason: 'Popular with other shoppers', sample: true },
]
