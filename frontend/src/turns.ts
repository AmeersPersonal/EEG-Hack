// Contract of POST /turns (backend/turns/TurnManager.java).

export type FieldType = 'choice' | 'multi' | 'text' | 'number' | 'date'
export type Field = { id: string; label: string; type: FieldType; options?: string[] | null; placeholder?: string | null }
export type Question = { prompt: string; fields: Field[] }
export type Offer = {
  id: string
  title: string
  when?: string | null
  where?: string | null
  partner: 'BILT' | 'LAVA'
  priceCents: number | null
  pointsCost?: number | null
  pointsCurrency?: string | null
  perk?: string | null
  reason: string
  simulated: boolean
  /** Where the price came from: real Bilt data, the member's own planned spend, or a SIMULATED LAVA price. */
  priceSource?: PriceSource | null
}
export type PriceSource = 'bilt' | 'member_spend' | 'simulated'
export const PRICE_SOURCE_LABEL: Record<PriceSource, string> = {
  bilt: 'Bilt price',
  member_spend: 'Your planned spend',
  simulated: 'Simulated price',
}
// Match the per-item limits enforced by Rewards on the server.
export function payable(cents: number | null): cents is number {
  return cents !== null && Number.isInteger(cents) && cents >= 1 && cents <= 10_000_000
}

export type Turn = { conversationId: string; kind: 'question' | 'offer' | 'done'; say: string; question?: Question | null; offer?: Offer | null }

export type TurnInput = {
  conversationId?: string | null
  message?: string
  answers?: Record<string, string>
  action?: 'add' | 'skip'
  offerTitle?: string
}

/** One line of the shared conversation (shown turn by turn on the main page, as bubbles in Chat mode). */
export type Entry =
  | { from: 'me'; text: string; action?: 'add' | 'skip' | 'say'; offerTitle?: string }
  | { from: 'concierge'; turn: Turn }
  | { from: 'error'; text: string; input?: TurnInput }

/** What the member's input looks like as a chat line. */
export function describe(input: TurnInput): string {
  if (input.action === 'add') return `Add ${input.offerTitle ?? 'it'}`
  if (input.action === 'skip') return `Skip ${input.offerTitle ?? 'it'}`
  if (input.answers && Object.keys(input.answers).length) {
    return Object.values(input.answers).filter(Boolean).join(' · ')
  }
  return input.message ?? ''
}

/** The concierge backend's "no AI key" error is not something a member can act on. */
export const readable = (reason: string) =>
  reason.includes('_API_KEY') ? 'The concierge is temporarily unavailable. Try again in a moment.' : reason

/** What the member decided about an offer, read from typed entries (older saved sessions fall back to the text). */
export function decisionFor(entries: Entry[], index: number, offerTitle: string): 'added' | 'skipped' | null {
  for (const e of entries.slice(index + 1)) {
    if (e.from !== 'me') continue
    const action = e.action ?? (e.text.startsWith('Add ') ? 'add' : e.text.startsWith('Skip ') ? 'skip' : 'say')
    if (action === 'say') continue
    if (e.offerTitle != null ? e.offerTitle === offerTitle : true) return action === 'add' ? 'added' : 'skipped'
  }
  return null
}
