CLAUDE.md — Bilt Concierge Backend (Travel × LAVA × Neighborhood)
> **System Role:** Stateful orchestration backend and security boundary bridging **Bilt Member MCP (Production)**, **Travel & LAVA Entertainment Adapters**, and **Bilt Checkout (Staging)** into a unified Bilt Neighborhood-style Concierge.
> **Event Context:** NYU EEG Hackathon (Dec 2026) — Bilt Track, Grand Prize, & Forward Deployed Challenge.
---
1. Core Architectural Mandates (NON-NEGOTIABLE)
   Every AI assistant (Claude Code / Cursor / etc.) and developer modifying code inside `/backend` MUST enforce these invariants:
   Two-Environment Strict Isolation:
   Production (`https://mcp.bilt.com/mcp` & Bilt OIDC): Uses real member accounts via OAuth 2.0 + PKCE (`S256`). Access tokens expire in 15 minutes; refresh tokens last 5 days. Never leak production tokens to logs, stdout, git, or client storage.
   Staging (`https://staging.partnerapi.biltrewards.com` & Bilt Checkout): Runs in guest mode only against a single pinned merchant (no real money moves).
   Secret Isolation Boundary:
   `BILT_CHECKOUT_CLIENT_ID` (`partner-bilt-hackathon`) and `BILT_CHECKOUT_CLIENT_SECRET` MUST ONLY exist in server environment variables and be used exclusively inside `backend/checkout/`.
   NEVER pass `client_secret` to the frontend. Only pass the short-lived `cst_` checkout session handoff token (30-min default TTL) to the client UI.
   Rate-Limit & Token Protection:
   Bilt Member MCP is strictly capped at 60 tool calls per minute per member.
   All MCP calls MUST route through `backend/mcp/` with token-bucket rate limiting, per-turn caching, and proactive token refresh (refresh at `T+13m` before expiry). No tight polling loops.
   Idempotency & Webhook Verification:
   Every Checkout session creation request MUST include a unique `Idempotency-Key` header.
   All incoming Bilt Checkout webhooks (`COMPLETED`, `CANCELLED`, `EXPIRED`) MUST verify the `webhook-signature` header using Bilt's `whpk_` Ed25519 public key before mutating state.
   Bonus-Point Gap Logging:
   Whenever an expected field, merchant catalog lookup, points redemption hook, or LAVA venue signal is missing between MCP and Checkout, log it structurally via `backend/gaps/` so the team can present a concrete product roadmap to Bilt judges.
---
2. Directory Structure & Mandatory `.spec.md` Rule
   Every subfolder inside `/backend` MUST contain a `.spec.md` file that serves as the living source of truth for that module.
```text
backend/
├── CLAUDE.md                  # Global backend rules, conventions, & update protocol (this file)
├── .env.example               # Template for required env vars (never commit real secrets)
├── pom.xml, mvnw, mvnw.cmd    # Spring Boot build (Maven wrapper, Java 23)
├── src/main/resources/application.properties
├── src/test/java/backend/
└── src/main/java/backend/
    ├── BackendApplication.java  # App bootstrap
    ├── health/
    │   └── .spec.md           # Spec: GET /health liveness endpoint
    ├── auth/
    │   └── .spec.md           # Spec: OAuth 2.0 + PKCE (S256), callback :45454, token rotation
    ├── mcp/
    │   └── .spec.md           # Spec: Bilt Member MCP HTTP transport, rate-limiter (≤60/min), schemas
    ├── ai/
    │   └── .spec.md           # Spec: AI gateway, chat, retrieval, itinerary & cart compiler
    ├── adapters/
    │   └── .spec.md           # Spec: Travel & LAVA stadium/venue/perks modular data adapters
    ├── demo/
    │   └── .spec.md           # Spec: SIMULATED mock-data endpoints and chat tools
    ├── checkout/
    │   └── .spec.md           # Spec: Bilt Checkout partner gateway, cst_ handoff tokens, Ed25519 webhooks
    ├── gameday/
    │   └── .spec.md           # Spec: read-only game-day plan (LAVA context + real Bilt restaurants/tables, never books)
    └── gaps/
        └── .spec.md           # Spec: MCP ↔ Checkout missing capability & judge feedback telemetry
```
---
3. Mandatory Update Protocol (Every Claude Edit)
   Whenever Claude creates, modifies, or deletes ANY file or function in `/backend`, Claude MUST execute the following 3-step checklist before finishing its response:
   Step A: Update the Subfolder's `.spec.md`
   Update the `.spec.md` inside the affected subfolder(s) so it always reflects the current state of the code:
   Module Purpose & Boundaries
   Data Contracts / Schemas (Inputs, Outputs, Environment Variables)
   Function Registry (Every function in that folder with its dual-audience summary)
   Known Edge Cases & Hackathon Gaps
   Step B: Add Dual-Audience Docblocks to Every New/Updated Function & File
   Every file header and every function/method MUST include a structured docblock containing BOTH a Developer Summary (technical mechanics, side effects, constraints) and a Client / Product Summary (user-facing value, business behavior, non-technical explanation).
   Use this exact docblock template in every file and above every function:
```typescript
/**
 * ============================================================================
 * @file / @function: <name>
 * @module: <subfolder name>
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Technical behavior, inputs/outputs, external API calls, rate limits,
 *   security boundaries, and error handling.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Plain-English explanation of what this does for the Bilt member, traveler,
 *   or merchant experience (suitable for demo slides, PMs, and judges).
 * ============================================================================
 */
```
(For Python backends, use the exact same `[DEV SUMMARY]:` and `[CLIENT / PRODUCT SUMMARY]:` tags inside triple-quoted `"""..."""` docstrings.)
Step C: Output a "Change Changelog (Dev + Client)" at the End of Every Response
At the end of every coding turn, Claude MUST output a concise summary table of every touched file and function:
File / Function	Subfolder `.spec.md` Updated?	Dev Summary (Technical)	Client Summary (User / Judge Value)
`path/to/file :: fnName()`	Yes	Exact technical change	Plain-English user/business impact
---
4. Subfolder `.spec.md` Required Template
   Whenever creating or updating any `<subfolder>/.spec.md`, strictly follow this structure:
```markdown
# Module Specification: `<subfolder-name>`

**Last Updated:** YYYY-MM-DD  
**Environment Scope:** [Production MCP | Staging Checkout | Internal Orchestrator]  
**Security Classification:** [Public-Safe | Session-Token Restricted | Server-Secret Isolated]

## 1. Purpose & Responsibilities
- Clear bullet points describing what this module owns and what it explicitly delegates.

## 2. Interfaces & Data Contracts
- **Inputs:** (Parameters, HTTP payloads, headers)
- **Outputs:** (Return types, JSON schemas, status codes)
- **External Dependencies:** (Endpoints, SDKs, env vars)

## 3. File & Function Index (Dual-Audience)

### `<filename>`
- **Dev Summary:** ...
- **Client Summary:** ...

#### `functionName(params)`
- **Dev Summary:** ...
- **Client Summary:** ...

## 4. Guardrails, Rate Limits & Hackathon Gaps
- Specific failure modes, token TTL handling, or missing Bilt API features discovered here.
```
---
5. Exact Bilt Technical Reference (Quick Lookup)
   MCP Endpoint (Prod): `https://mcp.bilt.com/mcp`
   MCP Auth Metadata: `https://mcp.bilt.com/.well-known/oauth-protected-resource`
   OIDC Auth Endpoint: `https://www.bilt.com/realms/BILT/protocol/openid-connect/auth`
   OIDC Token Endpoint: `https://www.bilt.com/realms/BILT/protocol/openid-connect/token`
   MCP Client ID: `hackathon-connector` (Public client, PKCE `S256` required, consent required)
   Exact Redirect URIs: `http://localhost:45454/callback` or `http://127.0.0.1:45454/callback`
   MCP Limits: Access token `15m`, Refresh token `5d`, Rate limit `60 calls/min/member`, Revoked Monday post-hackathon.
   Checkout Staging Partner Gateway: `https://staging.partnerapi.biltrewards.com`
   Checkout Staging Consumer Gateway: `https://staging.api.biltrewards.com`
   Checkout Staging Client ID: `partner-bilt-hackathon` (Secret stored ONLY in server `.env`)
   Checkout Session Flow: Backend creates session w/ `lookupUrl` + `Idempotency-Key` $\rightarrow$ returns `cst_` token (30m TTL) $\rightarrow$ Frontend mounts guest checkout $\rightarrow$ Backend verifies `whpk_` Ed25519 webhook signatures.
```