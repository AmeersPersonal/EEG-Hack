# Sports data for the Bilt × LAVA concierge

**First milestone** — A fictional Knicks fan can ask “When is the next home game, where can I buy tickets, what’s at the arena, and how did the last game finish?” Each answer shows its source and age. The same game appears in Events and chat. A personalized perk stays visibly simulated.

**Roadmap.** See [implemented retrieval and setup](../../lava-mock/SPORTS.md) for current behavior. This proposal targets string_data_retrieval at 9afa2b6. It interprets the supplied image.png as product ideas and a diagram of LAVA capabilities, not an API contract. The four [venue examples](venue-examples.json) are manually researched public facts, not live inventory. Local IDs, team associations and time zones are project metadata. Refresh intervals below are proposals subject to permissions and quotas.

## 1. Decide what to collect

Use a sports feed for changing facts, ticket discovery for listings, and approved venue pages for details missing from APIs. A listing does not prove attendance. A menu does not prove spend. Keep those distinctions in the data model.

| Priority and domain | Fields to collect | Preferred channel | Refresh and fallback |
|---|---|---|---|
| P0 league and season | sport, competition, season ID and dates, phase, conferences, divisions | Sports API plus curated league configuration | Weekly and at rollover. Preserve historical memberships |
| P0 teams | provider ID, franchise, city, name, abbreviation, aliases, venue history | Sports API and reviewed mappings | Daily during season. Keep dated aliases |
| P0 schedule | game ID, home and away IDs, neutral site, venue, UTC start, date precision, game number, round, status, reschedule reference | Sports games API | Daily season sync, hourly next 7 days, more often near start. Display TBD when needed |
| P0 scores | official status, period, clock, home and away totals, period splits, overtime, provider update time | Same games API, optional webhook | Batch active slate every 60 seconds if permitted. Recheck final after 15 minutes and next day |
| P0 venues | stable ID, name, aliases, address, coordinates, IANA time zone, configuration-specific capacity, website | Ticket venue API, official guide for gaps | Weekly. Never infer event capacity from building size |
| P0 ticket links | league, team, official landing page, source, observed time | NBA and MLB official directories | Refresh daily. Price and availability unknown |
| P1 venue logistics | public entrances, published opening time, accessible seating service, guest services, parking and transit links, event exceptions | Official venue or event guide, permitted HTML extraction | Weekly and day before event. Event override wins, otherwise link to guide |
| P1 concessions and retail | stand, section, concourse, category, menu, team store, published hours and prices, applicable events | Official directory or partner API | Weekly. Do not infer stock, dietary safety or live hours |
| P1 player and team context | player ID, name, position, current roster and effective dates, standings, record, rank, recent form | League-specific sports API or licensed feed | Daily and after finals. Mark unavailable fields |
| P2 detailed game data | box score, play ID, event type, sequence, participant IDs, score delta, corrections | Licensed stats feed or entitled webhook | During game, reconcile with final box score |
| P2 promotions | public theme night, sponsor, offer terms, eligible dates, redemption link | Official promotional calendar if allowed | Daily. Personal eligibility needs an authenticated feed |
| Partner only | reserved seats, sellable quantities, fees, holds, transfers, ticket redemption | Authorized ticketing integration | Query at selection and payment. Otherwise link out |
| Simulated until authorized | fan accounts, attendance, membership, purchases, spend, team points, private offers | Partner events or deterministic test fixtures | Event-driven. Never derive from public web activity |

## 2. Provider decisions and access

1. **Start with [BALLDONTLIE NBA](https://nba.balldontlie.io/).** Use server-side Authorization with GET /nba/v1/teams and /nba/v1/games on api.balldontlie.io. Query date windows, follow cursor pagination and map visitor to away. The documented free tier includes teams and games. Check entitlements before scheduling standings, box scores or [webhooks](https://www.balldontlie.io/webhooks). Validate timestamps and venue coverage on actual responses. [Terms](https://www.balldontlie.io/terms) exclude a substitute sports-data feed. Return application views, not a feed mirror.
2. **Use [NBA Tickets](https://nbatickets.nba.com/) and [MLB Tickets](https://www.mlb.com/tickets).** Scrape team pages from the league directories. Label links as team pages. No ticket API key required.
3. **Use venue pages only after reviewing their terms, robots rules and reuse rights.** The [four examples](venue-examples.json) provide the initial URL list and parser test cases. No domain is automatically approved by this document. If unavailable or disallowed, keep the official outbound link. No authenticated scraping, anti-bot workarounds or downloading seat maps for redistribution.
4. **Use Bilt MCP on demand** for signed-in member lookups. Use only permitted tools returned for that session. Never put personalized responses in the public sports cache. No production LAVA interface is assumed.

### Scraper design

Maintain a registry containing host, approved paths, permission review date, parser version, fields, request interval and expiry. Start with one concurrent request per host and conditional GET using ETag or Last-Modified. Prefer structured Event or Place data, then labeled HTML headings, lists and tables. Extract facts only. Reject navigation, scripts and untrusted markup before use in chat. Validate section labels as strings, retain event restrictions, and store source URL and content hash where permitted.

Pilot four distinct extraction cases: Miami section lists scoped to Heat games, Dallas concession names with concourse locations, New York amenities and Los Angeles aisle references. Test with small synthetic HTML fixtures. If a previously populated page yields zero rows or changes structure, quarantine the run and retain a dated last-known record within its allowed lifetime. Never erase a venue on an extraction failure.

## 3. Multi-league expansion

Start with all NBA teams as opponents and prioritize the four arenas in the existing fan seeds. A team can have several venues and a venue can host several teams. Add new competitions only after testing provider coverage, IDs, quotas and rights for each. [Provider coverage](https://www.balldontlie.io/) varies by sport.

| Rollout | Special cases and tests |
|---|---|
| NBA then WNBA | Quarters, multiple overtimes, preseason vs playoffs, shared arenas, season naming |
| NHL | Periods, overtime, shootout result separate from regulation, shared NBA arenas |
| MLB | Doubleheaders, home team batting last, innings and halves, postponed or suspended games |
| NFL | Week and season type, neutral sites, ties, flexible kickoff times |
| MLS and other soccer competitions | Draws, stoppage time, extra time, penalty shootouts, two-leg aggregate. Validate MLS coverage separately |

Use each sport's own status mapper and optional detail fields. Preserve provider status verbatim alongside normalized status. Never manufacture a clock or convert missing scores to zero.

## 4. How it fits this repository

```mermaid
flowchart TD
    Sports[Sports API] --> Job[LAVA Java importer]
    Tickets[Ticket discovery] --> Job
    Guides[Approved venue guides] --> Job
    Job --> Normalize[Validate and resolve IDs]
    Normalize --> Review[Ambiguous records for review]
    Normalize --> Store[(Local sports SQLite)]
    Store --> Read[Spring sports queries]
    Read --> Events[Events and game details]
    Read --> Chat[Concierge]
    Mock[Simulated fan and points] --> Chat
    Bilt[Authorized Bilt MCP] --> Chat
```

- Keep [LAVA fan tools](../../lava-mock/.spec.md) offline. Public sports imports run explicitly in the same jar. Do not embed credentials or network collectors there. Preserve [identity SQL and fan JSON](../../mock-data/README.md). Four existing fan records contain fictional upcoming games with MOCK IDs. Keep those in demo mode. A real team schedule alone does not assign a ticket to a fan.
- The LAVA jar owns Java collection and SQLite queries. Spring delegates through its existing HTTP adapter. See [retrieval instructions](../../lava-mock/SPORTS.md) for the shipped subset and current limitations.
- On this branch [LavaConnector](../../backend/src/main/java/backend/adapters/LavaConnector.java) loads lava-sample.json and [RagManager](../../backend/src/main/java/backend/ai/RagManager.java) searches those events. Have both chat and Events read a shared query service. Bring over EventsController and the React UI from integration or coordinate with its owner. Preserve legacy GET /events shape via a mapper. Add bounded GET /sports/games?teamId=...&from=...&to=..., /sports/games/{id} and /sports/venues/{id} for richer views. Sample and stale are independent flags.
- The integration UI currently assigns every event $120. For public listings replace Add with View tickets linking to the authorized seller. Never apply placeholder prices to real inventory. Keep simulated purchases in a separate demo flow.

### Storage and matching rules

| Table | Key and purpose |
|---|---|
| competition, season, team, venue | Stable internal IDs. team_season and team_venue store dated relationships |
| external_id | Unique provider, entity type and external ID maps to one internal ID |
| game | ID, season, two teams, venue, scheduled UTC instant or date, local zone, status, game number |
| score_snapshot | Game, provider and revision or content hash, observed time, score, clock and sport-specific detail |
| tickets | Game ID, team page, league directory, team scope and retrieval time |
| venue_fact | Venue, category, location, scope, optional game override, validity window |
| import_run and review_queue | Run times, counts, errors, unmatched candidates and resolution notes |

Every imported record carries provider, source reference without credentials, observed time, source update time if given, freshness deadline and simulated flag. Return provenance per field group so a real score and fictional benefit can share one screen.

Match the scheduled home team against its league directory. Ignore unknown or ambiguous teams and flagged neutral NBA games. Discard cached links when schedule details change. A team page never proves a game has available tickets.

Batch across users. One batched request per minute for six active hours costs 360 calls before pagination and retries. Track per-provider budgets separately. Honor Retry-After, back off with jitter on transient failures and stop on authorization errors. After two missed score intervals remove the live badge and show last update. Expire ticket offers independently. Record import lag, page count, duplicates, unresolved games and parser failures. Keep webhook delivery optional because the current backend is local-only.

## 5. LAVA diagram and Bilt product ideas

The image separates capture from engagement. Public sources supply event context. Private activities require an authorized system of record. Until then generate synthetic, repeatable events with event ID, fan ID, game ID, time, consent scope and simulated=true.

| Diagram input | Public portion | Partner or simulated portion |
|---|---|---|
| Ticketing | Schedule and seller link | Ownership, section, transfer, scan and attendance |
| Concessions POS | Public stands and menu | Order lines, spend, returns and points eligibility |
| Retail POS | Stores and public products | SKU purchase, refunds and member discounts |
| Mobile | Published app features | Opt-in check-ins, preferences, quiet hours and pass interactions |
| Internet of Things | Published amenities | Aggregated occupancy and queue telemetry from approved venue feeds |
| Infrastructure | Published parking and transit | Operational capacity, disruptions and service status from venue feeds |

For customer engagement, generate opt-in game reminders. For partner activation, surface eligible offers. For premium service, show verified membership perks. For venue operations, display authorized aggregate status only. Stored value, exclusive access, exclusive content, collectibles and smart tickets require issuer entitlements. Keep those simulated or link to the issuer.

| Screenshot idea | Implementation decision |
|---|---|
| One wallet | Pair get_loyalty_user with simulated get_team_points side by side. No conversion, combined balance or implied exchange rate |
| Earn and spend | Separate future work. Use a verified team program rule, explicit member link, consent, immutable ledger, one settlement per order and reversal handling. Keep real Bilt balances untouched |
| Rent Day | Query get_rent_day_offers_info. Show actual qualifying terms only. No assumed monthly bonus |
| Game-day dining | Search by venue and local time using get_restaurant_by_name and get_reservation_availability. Keep make_reservation withheld |
| Away travel | Derive destination and dates from confirmed game. Ask for origin and travelers before travel_flights_search, travel_hotel_search or get_transfer_partners |
| Past card spend | Defer. Never scrape statements. Even consented get_bilt_card_transactions requires validated merchant and eligibility rules before awarding anything |
| Nudges | Compute next reward, tier gap and check-in streak from the simulated ledger. Respect quiet hours and consent |
| Integration gaps | Preserve missing member ID and partner credit capability as gaps. Never join identities by name, venue or coincident dates |

The [current demo rules](../../backend/src/main/java/backend/demo/.spec.md) supersede the screenshot's exchange suggestion. See the [MCP catalog](../../backend/src/main/java/backend/mcp/.spec.md) for tool availability and restrictions.

## 6. Delivery order and acceptance

1. **Sports foundation** — Add schema, ID registry and offline fixtures for scheduled, live, final, delayed, postponed, cancelled and corrected games. Two imports produce identical business rows. No network calls during tests.
2. **NBA pilot** — Import the previous 7 and next 30 days for the four teams. Include opponents. Compare one completed and one upcoming game per team against the official schedule when available. Off-season empty results are valid. Exercise pagination, rate limits, time zones and reschedules.
3. **Ticket links** — Verify official team domains and scheduled home team associations. Keep inventory, reservation and pricing outside the collector.
4. **Venue guides** — Review each domain, implement approved parsers and compare with the four examples. Verify layout drift and fallback links. If permissions are unavailable, ship links only.
5. **Application integration** — Confirm the same game ID, local time, score and freshness in chat and Events. Verify fictional fan data stays labeled and no import changes points, check-ins or account links.
6. **Expansion** — Add a second sport with shared venues and different scoring. Only then enable broader league sync and partner event pilots. Track coverage and operating cost per league.

**First issue to assign** — Implement the NBA games reader with injected transport and two synthetic responses for the same game, one scheduled and one final. Verify a single game survives, the final score replaces the pending result and the fan seeds remain byte-for-byte identical. No provider credentials required for that issue.
