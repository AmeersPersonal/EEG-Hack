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

Field names match the Java records in `backend/`. All of these are live on the `integration` branch.

| Call | Backend |
|---|---|
| `GET /health` → `{status, biltSignedIn}` | `health/HealthController` |
| `GET /auth/status` → `{signedIn}`, `GET /auth/login` (302 to Bilt), `POST /auth/logout` | `auth/AuthController` |
| `POST /chat` `{conversationId, message}` → `{conversationId, reply}` | `ai/ChatController` → `ChatManager` |
| `GET /events` → `Event[]` | `adapters/EventsController` → `LavaConnector` |
| `POST /suggestions` `{preferences[], bought[]}` → `Suggestion[]` | `ai/ProductSuggestion` |
| `POST /checkout/session` → `{sessionId, token, expiresAt}` | `checkout/CheckoutController` → `Checkout` |
| `GET /checkout/session/{id}` → `{sessionId, status, updatedAt}` | same |
| `POST /checkout/session/{id}/items` `{items[]}` → `Purchase` (points per partner) | same → `Rewards` |

When the backend is **down** (or a route is missing), each call falls back to labelled sample data. When the backend is **up but refuses** (for example 503 "Check GEMINI_API_KEY"), the UI shows the backend's reason instead of sample data.

Security: the browser only ever receives the short-lived `cst_` checkout token. The client secret stays in the backend.

## Pages

Hash routes (no router package): `#/` Home, `#/concierge`, `#/events`, `#/for-you`, `#/cart`, `#/checkout`, `#/account`.

- **Checkout** is its own 3-step page: Review → Pay with Bilt → Done. It creates a staging session, attaches the cart (`/items`) so the backend computes points, then polls the session status. If checkout isn't configured on the backend, it says why and offers a clearly labelled demo preview (no session, no money).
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
