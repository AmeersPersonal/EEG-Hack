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

## Files

- `src/api.ts`: every backend call, each with a labelled sample fallback
- `src/types.ts`: TypeScript copies of the backend records
- `src/App.tsx`: the page
- `src/index.css`: styles
