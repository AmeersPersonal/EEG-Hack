# Frontend: Bilt Concierge (basic)

React + TypeScript + Vite. A minimal UI: chat with the concierge, LAVA events, product picks, a cart, and Bilt checkout.

## Run

```bash
cd frontend
npm install
npm run dev        # http://localhost:5173
```

In dev, every request to `/api/*` goes to the Spring backend at `http://localhost:8080` (with the `/api` prefix removed). Use a different backend with `BACKEND_URL=http://localhost:9000 npm run dev`.

If the backend is down or an endpoint doesn't exist yet, the UI shows sample data with a **sample** tag, so the frontend can be built before the backend is finished.

## API the frontend expects

Matches the `backend` branch (Ameer). Errors come back as Spring problem details (`detail`), which the UI shows as-is.

| Call | Backend |
|---|---|
| `GET /health` → `{status}` | `health/HealthController` |
| `GET /auth/status` → `{signedIn}`; `GET /auth/login` → `{authorizationUrl}` (opened in a new tab); `POST /auth/logout` | `auth/AuthController` |
| `POST /chat` `{conversationId, message}` → `{conversationId, reply}` | `ai/ChatController` |
| `GET /events` → `Event[]` (sample data) | `adapters/EventsController` |
| `POST /suggestions` `{preferences[], bought[]}` → `Suggestion[]` | `ai/ProductSuggestion` |
| `POST /checkout/sessions` `{items[], redeemPoints}` + header `X-Concierge` → `{sessionId, checkoutUrl, expiresAt}` | `checkout/CheckoutController` |
| `GET /checkout/sessions/{id}` → `{sessionId, status, updatedAt}`; `GET /checkout/sessions/{id}/rewards` → `Purchase` | same |
| `POST /checkout/sessions/{id}/simulate-payment` + `X-Concierge` (until a webhook key is set) | `checkout/WebhookController` |
| `GET /rewards`, `GET /gaps` | `CheckoutController`, `gaps/GapController` |

When the backend is **down** (or a route is missing), calls fall back to labelled sample data. When it is **up but refuses**, the UI shows its reason.

Security: the browser never gets a secret or card data. Payment happens on Bilt's hosted checkout page (`checkoutUrl`).

## Pages

Hash routes (no router package): `#/` Home, `#/concierge`, `#/events`, `#/for-you`, `#/cart`, `#/checkout`, `#/account`.

- **Checkout** is its own 3-step page: Review → Pay with Bilt → Done. It sends the cart to `POST /checkout/sessions`, opens Bilt's hosted checkout page in a new tab, shows the points the backend booked, and polls the session status. Until Bilt webhooks are set up, "Simulate payment" completes the session on the backend. If checkout isn't configured, it says why and offers a clearly labelled demo preview (no session, no money).
- **Products are placeholders:** the events list, picks and prices are fixed sample data for now. In the real app the concierge finds them from the conversation.
- The cart is kept in `localStorage`; an in-progress checkout in `sessionStorage`, so a refresh doesn't lose either.
- Prices are demo values (`EVENT_PRICE`, `PICK_PRICE` in `src/store.tsx`) until the catalog carries real ones.

## Files

- `src/api.ts`: every backend call, each with a labelled sample fallback
- `src/types.ts`: TypeScript copies of the backend records
- `src/router.tsx`: tiny hash router (`useRoute`, `Link`, `navigate`)
- `src/store.tsx`: app-wide state: backend status, Bilt sign-in, cart, chat
- `src/App.tsx`: header, nav and page switch
- `src/pages/`: one file per page, plus `shared.tsx` (event card, pick row) and `totals.ts`
- `src/index.css`: styles
