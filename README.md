# EEG-Hack: Bilt Concierge Backend

[Sports data retrieval and game-day API](lava-mock/SPORTS.md) covers the optional schedule, ticket, venue and dining imports.

A Spring Boot backend for a Bilt Neighborhood-style concierge: chat (Claude Haiku 5.5, with Google Gemini as a backup), Bilt member sign-in, Bilt Checkout (staging), a Bilt/LAVA rewards ledger and product suggestions.

## Requirements

- **JDK 23**, with `JAVA_HOME` pointing to it. Maven does not need to be installed; the project includes a wrapper.
- A Claude API key for chat, from [the Claude Console](https://console.anthropic.com). Optional: a Google Gemini key as a backup.
- Bilt Checkout credentials for payments.

Check your Java setup in PowerShell (`echo $env:JAVA_HOME`) or macOS/Linux (`echo $JAVA_HOME`).

## Setup

All commands run from the `backend` folder.

**1. Create your settings file**

```powershell
cd backend
Copy-Item .env.example .env      # macOS/Linux: cp .env.example .env
```

**2. Fill in `backend/.env`**

| Setting | Needed for | Notes |
|---|---|---|
| `ANTHROPIC_API_KEY` | Chat | From [the Claude Console](https://console.anthropic.com). |
| `ANTHROPIC_MODEL` | Optional | Defaults to `claude-haiku-5-5`. |
| `ANTHROPIC_EFFORT` | Optional | How hard Claude thinks: `low` (default, fastest), `medium`, `high`, `xhigh`, `max`. |
| `GEMINI_API_KEY` | Optional backup | Answers when Claude is out of service (usage or rate limit, outage, bad key) and for 2 minutes after. From [Google AI Studio](https://aistudio.google.com). Turn billing on (see below). Blank: no backup. |
| `GEMINI_MODEL` | Optional | Backup model; defaults to `gemini-4-hydrogen`. |
| `AI_FALLBACK_COOLDOWN` | Optional | How long Claude is skipped after a failure (ISO-8601, default `PT2M`). |
| `BILT_CHECKOUT_CLIENT_ID` | Payments | Already filled in. |
| `BILT_CHECKOUT_CLIENT_SECRET` | Payments | From Bilt. |
| `BILT_CHECKOUT_CUSTOMER_ID` | Optional | Customer id Bilt knows for this integration (default `eeg-hack-guest`). |
| `BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY` | Payment confirmation and rewards | `whpk_...` key from Bilt. |
| `BILT_MCP_ALLOWED_TOOLS` | Optional | Bilt tools to allow. `.env.example` lists the 65 read-only ones, which are also allowed when this is blank. |

The app starts without these, but the feature that needs a setting will not work until it is filled in. Never commit `.env`.

**3. Test and start**

```powershell
.\mvnw.cmd clean verify          # macOS/Linux: ./mvnw clean verify
.\mvnw.cmd spring-boot:run       # macOS/Linux: ./mvnw spring-boot:run
```

The server listens on `http://localhost:8080` and accepts connections from your computer only.

**4. Check that it is running** (in a second terminal)

```powershell
Invoke-RestMethod http://localhost:8080/health
```

**IntelliJ:** open the repository folder, add `backend/pom.xml` as a Maven project and set the project SDK to JDK 23.

## Using it

**Sign in with Bilt** (uses your real member account):

```powershell
(Invoke-RestMethod http://localhost:8080/auth/login).authorizationUrl
```

Open the link in your browser and approve. The sign-in callback uses port 45454. You need to sign in again after a restart.

**Chat:**

```powershell
Invoke-RestMethod http://localhost:8080/chat -Method Post -ContentType "application/json" -Body '{"message":"What is happening this week?"}'
```

**Pay** (staging; opens Bilt's checkout page, use a [test card](https://developers.bilt.com/docs/#checkout-sdk/description/quick-start)):

```powershell
$s = Invoke-RestMethod http://localhost:8080/checkout/sessions -Method Post -Headers @{"X-Concierge"="1"} -ContentType "application/json" -Body '{"items":[{"partner":"BILT","description":"Dinner","amountCents":4000}]}'
Start-Process $s.checkoutUrl
Invoke-RestMethod "http://localhost:8080/checkout/sessions/$($s.sessionId)"   # status
```

**Product suggestions:**

```powershell
Invoke-RestMethod http://localhost:8080/suggestions -Method Post -ContentType "application/json" -Body '{"preferences":["music"],"bought":["jazz-ticket"]}'
```

## Demo data

The fictional members, fans and team points in [`mock-data/`](mock-data/README.md) are served by the backend; nothing else needs to run. All of it is **simulated**. Bilt Points and LAVA team points are separate programs and are never converted into each other.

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

Use `"program":"BILT"` to earn demo Bilt Points instead (needs check-in consent, so not for unlinked Jordan). After pulling this change, reset the data once (below) so the database gets the new `partner_earnings` table.

**Plan a game day.** One read-only answer: the fan's perks, the nearby partner and what eating there earns, plus (when signed in with Bilt) real restaurants of that cuisine near the arena with open tables before tip-off. It never books a table and records no check-in:

```powershell
Invoke-RestMethod $b/gameday/LVA-2003/plan -Method Post -Headers $h -ContentType "application/json" -Body '{"venue":"Madison Square Garden","partySize":2}'
```

Signed out, `restaurants.status` is `signed_out` and the LAVA part still works.

In chat, give a demo id: "I am demo member BLT-1003. What can I get with my team points?"

To reset before a demo, stop the server, run `Remove-Item mock-data\bilt_identity.db, mock-data\lava_fans.local.json -ErrorAction SilentlyContinue`, and start it again.

## Endpoints

| Endpoint | Purpose |
|---|---|
| `GET /health` | Is the server up |
| `GET /auth/login`, `GET /auth/status`, `POST /auth/logout` | Bilt sign-in |
| `POST /chat` | Concierge chat |
| `POST /suggestions` | Product suggestions |
| `POST /checkout/sessions` | Start a payment for a list of items, optionally earning at a dining partner (`earn`) |
| `GET /checkout/sessions/{id}` | Payment status |
| `GET /checkout/sessions/{id}/rewards` | The Bilt/LAVA split of a purchase |
| `GET /rewards` | Points and amounts per partner |
| `POST /webhooks/bilt` | Payment events from Bilt |
| `GET /gaps` | Missing capabilities found so far |
| `GET /demo/members/{id}/fan`, `POST /demo/links` | Demo account linking |
| `GET /demo/fans/{id}`, `.../points`, `.../rewards`, `.../partner-earnings` | Demo fan data |
| `POST /demo/fans/{id}/checkins` | Demo check-in |
| `GET /demo/teams/{team}/offers` | Demo team perks |
| `POST /gameday/{fanId}/plan` | Game-day plan: perks, partner earn options, real nearby tables (read-only) |

The `POST /checkout/...`, `POST /demo/...` and `POST /gameday/...` endpoints require an `X-Concierge` header (any value).

## Payment confirmations

Reading a session's status asks Bilt while it is open, so a test payment shows up without a webhook. For webhooks, Bilt must be able to reach `/webhooks/bilt`, so you need a public HTTPS tunnel to port 8080, registered with Bilt. Do not configure the tunnel to rewrite the host to `localhost`: outsiders could then use your signed-in session.

**No webhook key yet?** Leave `BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY` empty and mark an open session as paid yourself:

```powershell
Invoke-RestMethod http://localhost:8080/checkout/sessions/<sessionId>/simulate-payment -Method Post -Headers @{"X-Concierge"="1"}
```

This works only from your computer and turns off once a key is set. Bilt has not confirmed such a payment, so say it is simulated in the demo.

## What is simulated or untested

- **LAVA events, products and "similar shoppers" are sample data.**
- **Rewards move no money.** Bilt Checkout is sent the items at full price; the Bilt/LAVA split and points exist only in this app.
- **Nothing is saved.** Sign-in, chats, payments and points are lost on restart.
- **Not yet tried against the real services:** Bilt sign-in and Claude. In Bilt Checkout, creating and reading a session work in staging; a card payment and webhooks are untested. Tests use local stand-ins.
- **Privacy:** chat sends your messages and Bilt account data to Google. On Google's unpaid tier that data can be used for training and read by human reviewers.

## More detail

Project rules are in [`backend/CLAUDE.md`](backend/CLAUDE.md). Each module under `backend/src/main/java/backend/` has a `.spec.md` describing it.
