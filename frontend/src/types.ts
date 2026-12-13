// Shapes mirror the Java records in backend/ (same field names, as Jackson serializes them).

export type Partner = 'BILT' | 'LAVA'

/** backend/ai/ChatManager.Reply */
export type ChatReply = { conversationId: string; reply: string }

/** backend/adapters/LavaConnector.Event */
export type LavaEvent = {
  id: string
  name: string
  venue: string
  city: string
  date: string
  perk: string
  sample: boolean
}

/** backend/ai/ProductSuggestion.Shopper (request body of POST /suggestions) */
export type Shopper = { preferences: string[]; bought: string[] }

/** backend/ai/ProductSuggestion.Suggestion */
export type Suggestion = { id: string; name: string; partner: Partner; reason: string; sample: boolean; priceCents?: number | null; priceSource?: 'simulated' | null }

/** backend/checkout/Checkout.Session: checkoutUrl is Bilt's hosted checkout page for this session */
export type CheckoutSession = { sessionId: string; checkoutUrl: string; expiresAt: string }

/** backend/checkout/Checkout.Status */
export type CheckoutStatus = { sessionId: string; status: string; updatedAt: string }

/** backend/checkout/Rewards.Item: one cart line sent with POST /checkout/sessions */
export type Item = { partner: Partner; description: string; amountCents: number }

/** backend/checkout/Rewards.Share and Rewards.Purchase */
export type Share = { subtotalCents: number; pointsRedeemed: number; payableCents: number; pointsEarned: number }
export type Purchase = { sessionId: string; status: string; shares: Partial<Record<Partner, Share>>; earn?: Earn | null }

/** priceMissing: the data had no price for this offer (logged as a backend gap); it counts as $0 for now. */
export type CartItem = { id: string; name: string; partner: Partner; priceCents: number; priceMissing?: boolean; earn?: Earn }

/** backend/checkout/Rewards.Account, keyed by partner */
export type Accounts = Partial<Record<Partner, { points: number; paidCents: number }>>

/** backend/gaps/GapLog.Gap */
export type Gap = { id: string; area: string; description: string; count: number; firstSeen: string }

/** Dining-partner earning tag sent with POST /checkout/sessions (backend/checkout, lava-mock PartnerEarningsService) */
export type Earn = { lavaFanId: string; diningPartnerId: string; program: Partner }

/** lava-mock envelope: every demo endpoint answers { status, ... } (snake_case, as the mock writes it) */
export type Envelope = { status: string; [key: string]: unknown }

export type DiningPartner = {
  partner_id: string
  name: string
  cuisine?: string
  points_multiplier?: number
  walk_minutes_from_venue?: number
  venue?: string
  matched_by?: string
}

export type EarnOption = { program: Partner; currency: string; points_per_dollar: number; earn: Earn }

export type UpcomingGame = { game_id: string; date: string; venue: string; opponent: string; home: boolean }

/** A SIMULATED restaurant near a venue (fictional name, not a real business). */
export type NearbySpot = { id: string; name: string; cuisine: string; best_for: 'pre-game' | 'post-game'; walk_minutes: number; distance_m: number; simulated: boolean }

/** A game from GET /sports/games: imported public schedule, or a SIMULATED demo game (sample/simulated true). */
export type CatalogGame = {
  id: string
  league: string
  date: string
  startUtc?: string | null
  startLocal?: string | null
  home: string
  away: string
  venueName?: string
  venueAddress?: string
  city?: string
  state?: string
  status?: string
  teamTicketUrl?: string
  ticketPrice?: { price_cents: number; price_source: string; simulated: boolean }
  /** SIMULATED fictional restaurants a short walk from the venue (3-5). */
  nearbyDining?: NearbySpot[]
  sample?: boolean
  simulated?: boolean
}

/** POST /gameday/{fanId}/plan (backend/gameday). Bilt trouble shows up in restaurants.status, never as an HTTP error. */
export type GameDayPlan = {
  lava: {
    simulated: boolean
    team: string
    tier: string
    venue: string
    next_home_game: UpcomingGame | null
    qualifying_offers: { offer_id: string; title: string; description?: string }[]
    dining_partner: DiningPartner | null
    bilt_rewards?: { eligible: boolean; reason?: string }
    earn_options?: EarnOption[]
    data_notice?: string
  }
  /** Next catalog game at the chosen venue (SIMULATED when sample/simulated), when the fan's own schedule has none there. */
  game?: CatalogGame
  dinner_window: { start: string; end: string; zone: string; based_on: string }
  restaurants: { source: string; simulated: boolean; status: string; needs?: unknown; error?: string; [key: string]: unknown }
  booking: { performed: boolean; note: string }
}

/** GET /demo/fans/{id}/partner-earnings */
export type PartnerEarning = {
  reference: string
  partner_id: string
  program: Partner
  amount_cents: number
  points: number
  status?: string
  created_at: string
}
export type PartnerEarnings = {
  status: string
  earnings: PartnerEarning[]
  total_bilt_points_earned: number
  total_team_points_earned: number
  rate_notice?: string
}

/** GET /demo/fans/{id}/points */
export type TeamPoints = {
  status: string
  currency: string
  balance: number
  lifetime_earned: number
  tier: string
  next_tier?: { tier: string; points_to_go: number } | null
}
