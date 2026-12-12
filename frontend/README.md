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

Field names match the Java records in `backend/`.

| Call | Backend | Status on `backend` branch |
|---|---|---|
| `GET /health` → 200 | health module | not exposed yet |
| `POST /chat` `{conversationId, message}` → `{conversationId, reply}` | `ChatManager.chat(...)` → `Reply` | service exists, no controller yet |
| `GET /events` → `Event[]` (`id, name, venue, city, date, perk, sample`) | `LavaConnector.events()` | service exists, no controller yet |
| `POST /suggestions` `{preferences[], bought[]}` → `Suggestion[]` (`id, name, partner, reason, sample`) | `ProductSuggestion.suggest(...)` | **live** |
| `POST /checkout/session` → `{sessionId, token, expiresAt}` | `Checkout.createSession()` → `Session` | service exists, no controller yet |
| `GET /checkout/session/{id}` → `{sessionId, status, updatedAt}` | `Checkout.status(id)` → `Status` | service exists, no controller yet |

Security: the browser only ever receives the short-lived `cst_` checkout token. The client secret stays in the backend.

## Files

- `src/api.ts`: every backend call, each with a labelled sample fallback
- `src/types.ts`: TypeScript copies of the backend records
- `src/App.tsx`: the page
- `src/index.css`: styles
