# Where real prices live in Bilt MCP replies

**Observed:** 2026-12-13 (hotels, fitness, offers, dining; flights from the 2026-12-12 call recorded in `backend/src/main/java/backend/mcp/.spec.md`), by calling the live Bilt Member MCP through the signed-in local backend (`POST /chat`, concierge asked to return each tool's raw JSON). Bilt can change these shapes, so re-check with a signed-in session before relying on a field.

Rule: the concierge only shows a **Bilt price** if Bilt returned that exact amount in this conversation. `TurnManager` checks this (see "Enforcement" below). Everything else is either the **member's planned spend** or a **SIMULATED** LAVA price.

## Price fields by tool

| Tool | Price field(s) | Format | Points price? |
|---|---|---|---|
| `travel_flights_search` | `data.offers[].total_price`, `data.offers[].total_points_required` | `"$112.40"` (string), whole number | Yes |
| `travel_hotel_search` | `data.results[].price_per_night`, `data.results[].price_total`; `data.num_nights` | `"$485.46"` (string) | No |
| `travel_hotel_room_rates` | `data.offers[].price`, `data.offers[].price_per_night` (also `data.top_offers[]`) | `"$485.46"` (string) | No |
| `get_classes_at_location` | `data.classes[].summaryDetails.price.cash`, `.price.points`, `.price.display` | `"$39"`, `3900`, `"$39 or 3,900 points …"` | Yes |
| `get_fitness_class_details` | `data.summaryDetails.pricing[] {amount, pricingType}` | `CC` = cash in dollars (`39`), `PWP` = points (`3900`) | Yes |
| `get_offers` → `rent_day.offers.offers[]` | `featured_inline_description` | free text, e.g. `"5,000 pts or $75 "` | Sometimes |
| `get_offers` → `cardholder.offers[]`, `get_cardholder_offers_info` | `value` (`""` in every offer seen), `value_type` | no amount observed | No |
| `omnisearch` (fitness/dining merchants) | `offers[].value` with `value_type` `EARN_POINTS` / `REDEEM_POINTS` | `"1X"`, `"100%"`: earn rates, **not prices** | No |
| `get_restaurant_by_name`, `get_reservation_availability` | none | no menu or cover price | No |

Notes from the replies:
- `travel_hotel_search` `model_guidance` itself says to call `travel_hotel_room_rates` for the top hotels "to get actual pricing before presenting". Room rates add a room name, bed type, board type and `cancellation` (`free_cancellation` / `unknown`).
- Hotel "Home Away from Home" stays are paid at the hotel (`points_booking_note`); no points price is returned for hotels.
- Fitness `display` text notes Bilt Cash applies only with a card at Bilt app checkout.
- Cardholder offers had `value: ""` and often placeholder `title`/`description` (`"title"`, `"description"`): no usable price.

## How each offer type is priced

| Offer | `priceCents` | `priceSource` | Shown as |
|---|---|---|---|
| Flight | `total_price` | `bilt` | Bilt price (+ `total_points_required` as points) |
| Hotel | lowest `travel_hotel_room_rates` `offers[].price_per_night` (≤ 3 hotels priced per turn) | `bilt` | Bilt price |
| Fitness class | `price.cash` / `pricing` `CC` | `bilt` | Bilt price (+ `PWP` points) |
| Rent Day experience | the `$` amount in `featured_inline_description` | `bilt` | Bilt price |
| Cardholder offer | none observed → `null` | — | "No price yet" |
| Dining | the amount the member typed as planned spend | `member_spend` | Your planned spend |
| LAVA ticket, perk, lounge pass, concession | catalog / `sim_lava_` `price_cents` | `simulated` | Simulated price |

## Enforcement (backend/turns/TurnManager.java)
- Every Bilt tool reply in a conversation is scanned for `$` amounts, points amounts and fitness `pricing` entries.
- A `bilt` price that is not in that set is dropped to `null` (gap `turns.bilt-price-unverified`). So is a `simulated` price on a BILT offer.
- A `member_spend` price must be a number the member typed.
- A LAVA offer must use `simulated`; anything else makes the offer invalid.
- Past 3 `travel_hotel_room_rates` calls in one turn, the next call gets a tool error and Bilt is not called.
