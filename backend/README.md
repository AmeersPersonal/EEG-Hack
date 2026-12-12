# Backend: Bilt Concierge (Spring Boot 4, Java 17+)

## Run backend + frontend together

```bash
cd frontend
npm install
npm run dev        # starts the backend too, then open http://localhost:5173
```

`npm run dev` checks `http://127.0.0.1:8080/health`. If nothing answers, it runs `./mvnw spring-boot:run` in `backend/` (using a Java 17+ found by `/usr/libexec/java_home` on a Mac, and the keys in `backend/.env` if it exists) and prints its output with a `[backend]` prefix. The first run downloads Maven and the dependencies, so give it a minute or two. Ctrl-C stops both.

To run the backend yourself instead: `cd backend && ./mvnw spring-boot:run`, then `SKIP_BACKEND=1 npm run dev`.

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
