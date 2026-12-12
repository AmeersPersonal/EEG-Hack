# EEG-Hack: Bilt Concierge Backend

A Spring Boot backend for a Bilt Neighborhood-style concierge: chat (Google Gemini), Bilt member sign-in, Bilt Checkout (staging), a Bilt/LAVA rewards ledger and product suggestions.

## Requirements

- **JDK 23**, with `JAVA_HOME` pointing to it. Maven does not need to be installed; the project includes a wrapper.
- A Google Gemini API key for chat.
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
| `GEMINI_API_KEY` | Chat | From [Google AI Studio](https://aistudio.google.com). Turn billing on (see below). |
| `GEMINI_MODEL` | Optional | Defaults to `gemini-4-hydrogen`. |
| `BILT_CHECKOUT_CLIENT_ID` | Payments | Already filled in. |
| `BILT_CHECKOUT_CLIENT_SECRET` | Payments | From Bilt. |
| `BILT_CHECKOUT_CUSTOMER_ID` | Optional | Customer id Bilt knows for this integration (default `eeg-hack-guest`). |
| `BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY` | Payment confirmation and rewards | `whpk_...` key from Bilt. |
| `BILT_MCP_ALLOWED_TOOLS` | Optional | Extra Bilt tools to allow besides read-only ones. |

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

## Endpoints

| Endpoint | Purpose |
|---|---|
| `GET /health` | Is the server up |
| `GET /auth/login`, `GET /auth/status`, `POST /auth/logout` | Bilt sign-in |
| `POST /chat` | Concierge chat |
| `POST /suggestions` | Product suggestions |
| `POST /checkout/sessions` | Start a payment for a list of items |
| `GET /checkout/sessions/{id}` | Payment status |
| `GET /checkout/sessions/{id}/rewards` | The Bilt/LAVA split of a purchase |
| `GET /rewards` | Points and amounts per partner |
| `POST /webhooks/bilt` | Payment events from Bilt |
| `GET /gaps` | Missing capabilities found so far |

The `POST /checkout/...` endpoints require an `X-Concierge` header (any value).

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
- **Not yet tried against the real services:** Bilt sign-in and Gemini. In Bilt Checkout, creating and reading a session work in staging; a card payment and webhooks are untested. Tests use local stand-ins.
- **Privacy:** chat sends your messages and Bilt account data to Google. On Google's unpaid tier that data can be used for training and read by human reviewers.

## More detail

Project rules are in [`backend/CLAUDE.md`](backend/CLAUDE.md). Each module under `backend/src/main/java/backend/` has a `.spec.md` describing it.
