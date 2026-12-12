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
export type Suggestion = { id: string; name: string; partner: Partner; reason: string; sample: boolean }

/** backend/checkout/Checkout.Session: checkoutUrl is Bilt's hosted checkout page for this session */
export type CheckoutSession = { sessionId: string; checkoutUrl: string; expiresAt: string }

/** backend/checkout/Checkout.Status */
export type CheckoutStatus = { sessionId: string; status: string; updatedAt: string }

/** backend/checkout/Rewards.Item: one cart line sent with POST /checkout/sessions */
export type Item = { partner: Partner; description: string; amountCents: number }

/** backend/checkout/Rewards.Share and Rewards.Purchase */
export type Share = { subtotalCents: number; pointsRedeemed: number; payableCents: number; pointsEarned: number }
export type Purchase = { sessionId: string; status: string; shares: Partial<Record<Partner, Share>> }

/** priceMissing: the data had no price for this offer (logged as a backend gap); it counts as $0 for now. */
export type CartItem = { id: string; name: string; partner: Partner; priceCents: number; priceMissing?: boolean }

/** backend/checkout/Rewards.Account, keyed by partner */
export type Accounts = Partial<Record<Partner, { points: number; paidCents: number }>>

/** backend/gaps/GapLog.Gap */
export type Gap = { id: string; area: string; description: string; count: number; firstSeen: string }
