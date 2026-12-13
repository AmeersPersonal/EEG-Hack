# EEG-Hack: Bilt Concierge

A Bilt Neighborhood-style concierge built for the NYU EEG Hackathon (Bilt track). A member chats with Coo, a 3D pigeon concierge, who plans nights out around games and events, suggests products, finds flights and restaurants, and puts what the member approves into a cart that is paid through Bilt Checkout. Bilt member data comes from the real Bilt MCP server once the member signs in; LAVA fan loyalty (team points, perks, dining partners) is simulated.

## What's in the repository

| Folder | What it is |
|---|---|
| [`frontend/`](frontend/README.md) | React + TypeScript + Vite web app: the concierge, game-day planner, explore, trips, cart, checkout and account pages, and the three.js pigeon. |
| [`backend/`](backend/CLAUDE.md) | Spring Boot (Java 23) server and security boundary: AI chat (Claude Haiku 5.5, Gemini as backup), Bilt sign-in and MCP, Bilt Checkout (staging), the Bilt/LAVA rewards ledger, game-day plans and sports data. |
| [`lava-mock/`](lava-mock/.spec.md) | The simulated LAVA fan-loyalty service and the sports data importer ([SPORTS.md](lava-mock/SPORTS.md)). The backend compiles these sources in, so it does not need to run on its own. |
| [`mock-data/`](mock-data/README.md) | Fictional Bilt members, LAVA fans and team points used by the demo. |
| [`docs/sports/`](docs/sports/README.md) | Research and plan for the sports, ticket, venue and dining data. |
| [`deploy/`](deploy/) | Scripts to share the app from your computer through ngrok, or to build the public demo container (`Dockerfile.vercel`). |

```text
Browser (frontend, :5173)  --/api/*-->  Spring backend (:8080)  -->  Claude / Gemini
                                              |                 -->  Bilt MCP + sign-in (production, your real account)
                                              |                 -->  Bilt Checkout (staging, no real money)
                                              +-- LAVA mock + mock-data (simulated, in-process)
```

The browser never sees a secret or card data: keys stay in `backend/.env`, and payment happens on Bilt's hosted checkout page.

## Requirements

- **JDK 23 or newer**, with `JAVA_HOME` pointing to it. Maven does not need to be installed; the backend includes a wrapper.
- **Node.js** (with npm) for the frontend.
- A Claude API key for chat, from [the Claude Console](https://console.anthropic.com). Optional: a Google Gemini key as a backup.
- Bilt Checkout credentials for payments.

Check your Java setup in PowerShell (`echo $env:JAVA_HOME`) or macOS/Linux (`echo $JAVA_HOME`).

## Quick start

**1. Create the backend settings file**

```powershell
cd backend
Copy-Item .env.example .env      # macOS/Linux: cp .env.example .env
```

Fill it in (see [Configuration](#configuration)). The app starts with it empty, but chat and payments will not work until their settings are filled in. Never commit `.env`.

**2. Start the whole app**

```powershell
cd frontend
npm install
npm run dev
```

Open http://localhost:5173. `npm run dev` checks whether the backend answers at `http://127.0.0.1:8080/health`; if not, it starts it (`mvnw spring-boot:run` in `backend/`) and prints its output with a `[backend]` prefix. The first run downloads Maven and the dependencies, so give it a minute or two. Ctrl+C stops both.

To run the backend yourself instead, start it in `backend/` (`.\mvnw.cmd spring-boot:run`, or `./mvnw spring-boot:run` on macOS/Linux), then start the frontend with `SKIP_BACKEND=1 npm run dev`. Use another backend address with `BACKEND_URL=http://localhost:9000 npm run dev`.

If the backend is down or a route is missing, the frontend shows labelled **sample** data instead, so it stays usable.

**IntelliJ:** open the repository folder, add `backend/pom.xml` as a Maven project and set the project SDK to JDK 23.

## Using the app

- **Concierge** (home): message it like a person. Coo asks short questions (with answer chips) and brings one find at a time as an approval card. Nothing reaches the cart without your tap. Settings can switch home to a plain chat thread.
- **Game day**: pick a game and get one plan for the night: your team perks, a nearby dining partner and what eating there earns, and (when signed in) real restaurants near the arena with open tables before tip-off. It never books.
- **Explore**: public game schedules, LAVA events with their perks, and product picks. **Trips** searches flights through Bilt (sign-in needed); booking happens on Bilt.
- **Cart** and **Checkout**: review, then pay on Bilt's hosted page (staging; use a [test card](https://developers.bilt.com/docs/#checkout-sdk/description/quick-start)).
- **Account**: Bilt sign-in, points, logged API gaps, and your concierge's name and outfit.
- **Activity** (top bar): what's next, what's been done, and what the concierge may and may not do.

**Sign in with Bilt** from the Account page. It uses your real member account; the sign-in callback uses port 45454, and you need to sign in again after a backend restart. Signed out, the concierge plans for the simulated demo member BLT-1003.

## Configuration

All settings live in `backend/.env`.

| Setting | Needed for | Notes |
|---|---|---|
| `ANTHROPIC_API_KEY` | Chat | From [the Claude Console](https://console.anthropic.com). |
| `ANTHROPIC_MODEL` | Optional | Defaults to `claude-haiku-5-5`. |
| `ANTHROPIC_EFFORT` | Optional | How hard Claude thinks: `low` (default, fastest), `medium`, `high`, `xhigh`, `max`. |
| `GEMINI_API_KEY` | Optional backup | Answers when Claude is out of service (usage or rate limit, outage, bad key) and for 2 minutes after. From [Google AI Studio](https://aistudio.google.com). Turn billing on (see [privacy](#what-is-simulated-or-untested)). Blank: no backup. |
| `GEMINI_MODEL` | Optional | Backup model; defaults to `gemini-4-hydrogen`. |
| `AI_FALLBACK_COOLDOWN` | Optional | How long Claude is skipped after a failure (ISO-8601, default `PT2M`). |
| `BILT_CHECKOUT_CLIENT_ID` | Payments | Already filled in. |
| `BILT_CHECKOUT_CLIENT_SECRET` | Payments | From Bilt. |
| `BILT_CHECKOUT_CUSTOMER_ID` | Optional | Customer id Bilt knows for this integration (default `eeg-hack-guest`). |
| `BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY` | Payment confirmation and rewards | `whpk_...` key from Bilt. |
| `BILT_MCP_ALLOWED_TOOLS` | Optional | Bilt tools to allow. `.env.example` lists the 65 read-only ones, which are also allowed when this is blank. |

Optional game schedules, tickets, venue and dining data are imported separately: see [lava-mock/SPORTS.md](lava-mock/SPORTS.md).

## Tests

```powershell
cd backend
.\mvnw.cmd clean verify          # macOS/Linux: ./mvnw clean verify
```

```powershell
cd frontend
npm ci
npx playwright install chromium  # or set CHROMIUM_PATH to an existing Chromium
npm test
```

The frontend suite starts Vite on port 15173, mocks the API and needs no credentials. The `lava-mock` tests run with `.\mvnw.cmd verify` in `lava-mock/`.

## Demo data

The fictional members, fans and team points in [`mock-data/`](mock-data/README.md) are served by the backend; nothing else needs to run. All of it is **simulated**. Bilt Points and LAVA team points are separate programs and are never converted into each other.

In chat, give a demo id: "I am demo member BLT-1003. What can I get with my team points?"

To reset before a demo, stop the server, run `Remove-Item mock-data\bilt_identity.db, mock-data\lava_fans.local.json -ErrorAction SilentlyContinue`, and start it again.

You can also drive the demo directly against the backend:

```powershell
$b = "http://localhost:8080"; $h = @{"X-Concierge"="1"}
Invoke-RestMethod $b/demo/fans/LVA-2001/points
# Jordan (BLT-1004) has not linked yet: link, then check in
Invoke-RestMethod $b/demo/links -Method Post -Headers $h -ContentType "application/json" -Body '{"biltMemberId":"BLT-1004","lavaFanId":"LVA-2004","consentScope":"full"}'
Invoke-RestMethod $b/demo/fans/LVA-2004/checkins -Method Post -Headers $h -ContentType "application/json" -Body '{"venue":"Crypto.com Arena"}'
```

**Earn at a dining partner.** Pay through checkout with an `earn` tag naming the fan, the partner from the check-in's `dining_partner`, and **one** program. The points arrive when the payment completes (here, simulated) and are taken back on a refund:

```powershell
$s = Invoke-RestMethod $b/checkout/sessions -Method Post -Headers $h -ContentType "application/json" -Body '{"items":[{"partner":"LAVA","description":"Noodles before the game","amountCents":4000}],"earn":{"lavaFanId":"LVA-2003","diningPartnerId":"DP-NYC-01","program":"LAVA"}}'
Invoke-RestMethod $b/checkout/sessions/$($s.sessionId)/simulate-payment -Method Post -Headers $h
Invoke-RestMethod $b/demo/fans/LVA-2003/partner-earnings   # 500 KnicksPoints (5/$ x 2.5)
```

Use `"program":"BILT"` to earn demo Bilt Points instead (needs check-in consent, so not for unlinked Jordan).

**Plan a game day** (read-only; signed out, `restaurants.status` is `signed_out` and the LAVA part still works):

```powershell
Invoke-RestMethod $b/gameday/LVA-2003/plan -Method Post -Headers $h -ContentType "application/json" -Body '{"venue":"Madison Square Garden","partySize":2}'
```

## Backend API

The frontend reaches these through `/api/*`. The backend listens on `http://localhost:8080` and accepts connections from your computer only.

| Endpoint | Purpose |
|---|---|
| `GET /health` | Is the server up |
| `GET /auth/login`, `GET /auth/status`, `POST /auth/logout` | Bilt sign-in |
| `POST /turns` | Concierge turns for the guided home page |
| `POST /chat`, `POST /chat/stream` | Concierge chat |
| `POST /suggestions` | Product suggestions |
| `GET /events` | LAVA events (sample data) |
| `GET /sports/games`, `GET /sports/games/{id}`, `GET /sports/venues/{id}`, `POST /sports/refresh` | Imported game schedules and venues |
| `POST /travel/flights`, `POST /travel/events/{eventId}/plan` | Flight search and trip plans through Bilt |
| `POST /checkout/sessions` | Start a payment for a list of items, optionally earning at a dining partner (`earn`) |
| `GET /checkout/sessions/{id}` | Payment status |
| `GET /checkout/sessions/{id}/rewards` | The Bilt/LAVA split of a purchase |
| `GET /rewards` | Points and amounts per partner |
| `POST /webhooks/bilt` | Payment events from Bilt |
| `GET /gaps` | Missing capabilities found so far |
| `GET /demo/members/{id}/fan`, `POST /demo/links` | Demo account linking |
| `GET /demo/fans/{id}`, `.../points`, `.../rewards`, `.../partner-earnings`, `.../games` | Demo fan data |
| `POST /demo/fans/{id}/checkins` | Demo check-in |
| `GET /demo/teams/{team}/offers` | Demo team perks |
| `POST /gameday/{fanId}/plan` | Game-day plan: perks, partner earn options, real nearby tables (read-only) |

The `POST /checkout/...`, `POST /demo/...` and `POST /gameday/...` endpoints require an `X-Concierge` header (any value). Each backend module's `.spec.md` has the exact contracts.

## Payment confirmations

Reading a session's status asks Bilt while it is open, so a test payment shows up without a webhook. For webhooks, Bilt must be able to reach `/webhooks/bilt`, so you need a public HTTPS tunnel to port 8080, registered with Bilt. Do not configure the tunnel to rewrite the host to `localhost`: outsiders could then use your signed-in session.

**No webhook key yet?** Leave `BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY` empty and mark an open session as paid yourself (the frontend offers this too):

```powershell
Invoke-RestMethod http://localhost:8080/checkout/sessions/<sessionId>/simulate-payment -Method Post -Headers @{"X-Concierge"="1"}
```

This works only from your computer and turns off once a key is set. Bilt has not confirmed such a payment, so say it is simulated in the demo.

## Sharing the app

- **From your computer:** `.\deploy\share.ps1 [-Hours 2] [-AllowEmail a@x.com]` builds the frontend and backend, serves both on port 8080, has you sign in to Bilt, then opens an ngrok tunnel protected by a one-time passcode (and optionally a Google account allow list). It shuts everything down when the time is up. Needs ngrok, Node and JDK 23+.
- **Public demo:** `deploy/prepare.sh` assembles a build context and `Dockerfile.vercel` packages the frontend and backend in one container. It runs with `APP_PUBLIC_DEMO=true`, which blocks open Bilt sign-in; keep it that way for anything public.

## What is simulated or untested

- **LAVA fans, events, products and "similar shoppers" are sample data.**
- **Rewards move no money.** Bilt Checkout is sent the items at full price; the Bilt/LAVA split and points exist only in this app.
- **Little is saved.** Sign-in, chats and payments are lost when the backend restarts; demo data is kept until you reset it.
- **Not yet tried against the real services:** Bilt sign-in and Claude. In Bilt Checkout, creating and reading a session work in staging; a card payment and webhooks are untested. Tests use local stand-ins.
- **Privacy:** with the Gemini backup on, chat can send your messages and Bilt account data to Google. On Google's unpaid tier that data can be used for training and read by human reviewers.

## More detail

- Frontend pages, files and the pigeon: [`frontend/README.md`](frontend/README.md)
- Backend rules: [`backend/CLAUDE.md`](backend/CLAUDE.md); each module under `backend/src/main/java/backend/` has a `.spec.md`
- LAVA mock: [`lava-mock/.spec.md`](lava-mock/.spec.md); sports data: [`lava-mock/SPORTS.md`](lava-mock/SPORTS.md)
