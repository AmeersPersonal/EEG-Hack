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

/** backend/checkout/Checkout.Session: only the short-lived cst_ token ever reaches the browser */
export type CheckoutSession = { sessionId: string; token: string; expiresAt: string }

/** backend/checkout/Checkout.Status */
export type CheckoutStatus = { sessionId: string; status: string; updatedAt: string }

export type CartItem = { id: string; name: string; partner: Partner }
