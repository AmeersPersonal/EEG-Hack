# Backend: Bilt Concierge (Spring Boot 4, Java 17+)

## Run backend + frontend together

```bash
# terminal 1: backend on :8080
cd backend
cp .env.example .env          # fill in GEMINI_API_KEY etc. (never commit .env)
set -a; source .env; set +a
./mvnw spring-boot:run

# terminal 2: frontend on :5173 (proxies /api/* to :8080)
cd frontend
npm install
npm run dev
```

Open http://localhost:5173. The badge says **Backend connected** when `/health` answers.

## What works without any keys
- `GET /events`, `POST /suggestions`, `GET /health`, `GET /gaps`, `GET /rewards`.
- `POST /chat` answers 503 "Check GEMINI_API_KEY"; checkout answers 503 until the staging secret and lookup URL are set. The UI shows those reasons.

## Keys
| Variable | Needed for |
|---|---|
| `GEMINI_API_KEY` | chat |
| `BILT_CHECKOUT_CLIENT_SECRET`, `BILT_CHECKOUT_LOOKUP_URL` | checkout (staging only) |
| none (sign in via the UI) | Bilt member data in chat: "Sign in with Bilt" runs OAuth + PKCE through `localhost:45454/callback` |

See `CLAUDE.md` for the architecture rules and each module's `.spec.md`.
