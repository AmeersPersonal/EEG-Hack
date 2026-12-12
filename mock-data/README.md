# Mock data: Bilt × LAVA prototype

> **SIMULATED / MOCK DATA.** Every person, email (`@example.com`), ID, pass, offer and dining partner here is fictional, made up for a hackathon prototype. None of it is real Bilt or LAVA data, and there are no real credentials anywhere in this repo. Team and arena names are only there to make the demo feel realistic.

| File | Store | What it holds |
|---|---|---|
| [`bilt_identity.sql`](bilt_identity.sql) | SQL seed (tracked) | Bilt members, LAVA fan identities, consent links, dining partners, team currencies, tiers, **made-up** exchange rates, exchange transactions |
| [`lava_fans.json`](lava_fans.json) | NoSQL seed (tracked) | One document per LAVA fan: profile, check-ins, upcoming games, offers, team points balance, points ledger, rewards catalog |
| `bilt_identity.db` | generated, gitignored | Working SQLite DB, built from the `.sql` file the first time the server starts |
| `lava_fans.local.json` | generated, gitignored | Working copy of the fan documents, copied from `lava_fans.json` the first time the server starts |

The server never writes to the two tracked seed files. `link_accounts` writes to `bilt_identity.db`, `record_checkin` writes to `lava_fans.local.json`, and `exchange_team_points` writes to both. Running a demo leaves no changes in git.

## Demo users

| Bilt member | City | Bilt status | Points | LAVA fan | Team | LAVA tier | Linked? |
|---|---|---|---|---|---|---|---|
| BLT-1001 Maya Rivera | Miami, FL | Gold | 48,250 | LVA-2001 | Miami Heat | Season Ticket | yes (`full`) |
| BLT-1002 Derek Okafor | Dallas, TX | Silver | 12,400 | LVA-2002 | Dallas Mavericks | Mini Plan | yes (`profile_and_checkins`) |
| BLT-1003 Priya Shah | New York, NY | Platinum | 131,900 | LVA-2003 | New York Knicks | Season Ticket | yes (`full`) |
| BLT-1004 Jordan Kim | Los Angeles, CA | Blue | 2,150 | LVA-2004 | Los Angeles Lakers | Single Game | **no**: used to demo the consent flow |

## What lives where, and why

**SQL: identity and consent.** This data connects two companies' accounts and represents a member's consent, so it has to stay consistent:
- `email` and `pass_id` are `UNIQUE`. `identity_links` makes both `bilt_member_id` and `lava_fan_id` `UNIQUE`, which allows only one link per person on each side.
- Foreign keys stop a link from pointing at a member or fan that doesn't exist (`PRAGMA foreign_keys = ON`, set on every connection).
- `CHECK` constraints guard `bilt_status`, the 2-letter uppercase `state`, `points_balance >= 0`, `consent_scope`, and dining partner multipliers.
- Linking is a single transactional insert. `consented_at` is stored as ISO 8601 UTC.
- `dining_partners` is small reference data that gets joined against (venue → partner).

**NoSQL: fan activity.** LAVA data is per fan, nested, mostly appended to, and varies in shape:
- Each fan is read and written as one unit (profile + check-ins + games + offers), so there are no joins.
- `checkins` grows on every game day.
- Shapes differ on purpose. Miami has `family_members`. Dallas has `merch_history`. The Knicks fan has `parking` and `fan_profile.accessibility`. The single-game Lakers fan has `last_seat` instead of `seat_section` and no check-ins yet. In SQL each of these would need nullable columns or extra tables.

**Team points span both sides, on purpose:**
- **SQL** holds the *rules and money movement*: `team_currencies` (earn rules), `loyalty_tiers`, `exchange_rates`, and `exchange_transactions`. These need to be consistent and auditable. Each one is a single source of truth shared by every fan of a team, with foreign keys and `CHECK`s (rates > 0, cap ≥ minimum, bonus 0–100%, amounts > 0). An exchange also credits `bilt_members.points_balance` in the same SQL transaction.
- **JSON** holds each *fan's own points life*: `points` (balance, lifetime earned, team tier, plus an optional `streak` on the Knicks fan), a signed `ledger` (earn > 0, redeem and exchange < 0), and a team-specific `rewards_catalog`. It is per fan, append-heavy and varies in shape.
- `exchange_team_points` is all or nothing. The SQL insert and credit run in one transaction, the JSON ledger write happens inside it before the commit, and if either side fails both are undone.

The two sides share one key, `lava_fan_id` (for example `LVA-2001`). It is the primary key in `lava_fans` (SQL) and both the top-level key and `_id` of each JSON document. Top-level keys starting with `_` in the JSON file (such as `_comment`) are metadata, not fans.

## Team loyalty points (all MADE UP)

LAVA is white-label: each team runs its own branded currency, ledger, tiers and rewards marketplace. Bilt runs one network-wide currency, Bilt Points. The mock shows the two merging: team points convert into Bilt Points.

> **Every currency name, earn rule, tier, reward cost and exchange rate below is invented for this demo.** None of them is a real team, LAVA or Bilt program or rate.

| Team | Currency | Earn: pts per $ / check-in / streak bonus | Tiers (lifetime points) | Team pts per Bilt Point | Min | Daily cap | Rent-day bonus |
|---|---|---|---|---|---|---|---|
| Miami Heat | HeatPoints | 10 / 250 / 500 | Ember 0 · Blaze 10,000 · Inferno 40,000 | 4 | 1,000 | 10,000 | +10% |
| Dallas Mavericks | MavsPoints | 12 / 100 / 300 | Rider 0 · Ranger 5,000 · Lone Star 15,000 | 5 | 500 | 5,000 | +15% |
| New York Knicks | KnicksPoints | 5 / 300 / 1,000 | Garden Rookie 0 · Garden Regular 6,000 · Garden Icon 25,000 | 3 | 1,500 | 12,000 | +5% |
| Los Angeles Lakers | LakersPoints | 15 / 200 / 400 | Sixth Man 0 · Starting Five 3,000 · Banner Club 12,000 | 6 | 600 | 6,000 | +20% |

Exchange math uses whole numbers only:
- Bilt Points = ⌊team points ÷ rate⌋. Points left over (less than one Bilt Point's worth) stay in the balance.
- On the 1st of the month (UTC), add ⌊Bilt Points × bonus% ÷ 100⌋.
- The minimum and the daily cap are in team points, per fan, per UTC day.
- The streak bonus is paid on each home check-in once a fan has 3+ home games in a row.

Consent: an exchange needs the Bilt member linked to that exact fan with `consent_scope = full`, the only existing scope that covers offers and checkout.

| Fan | Balance | Story |
|---|---|---|
| LVA-2001 Miami | 23,750 HeatPoints · Inferno | **Close to a big reward:** 1,250 short of the courtside upgrade (25,000) |
| LVA-2002 Dallas | 12,032 MavsPoints · Lone Star | **Big spender** (jersey, group package). Linked as `profile_and_checkins`, so exchange is blocked by consent scope |
| LVA-2003 New York | 6,317 KnicksPoints · Garden Regular | **Long streak:** 4 home games in a row. Has one past exchange (SQL id 1) |
| LVA-2004 Los Angeles | 2,400 LakersPoints · Sixth Man | **Can't exchange yet:** not linked. Works after `link_accounts` with scope `full` |

## Reset the data

Stop the server, delete the two generated files, and start it again. Both are rebuilt from the seeds. This puts LA back to not linked, removes the demo check-ins, and undoes demo exchanges: team balances and ledgers, `exchange_transactions` rows, and Bilt Points credits.

```bash
rm -f mock-data/bilt_identity.db mock-data/lava_fans.local.json
```

PowerShell: `Remove-Item mock-data\bilt_identity.db, mock-data\lava_fans.local.json -ErrorAction SilentlyContinue`

To change the starting data for everyone, edit the seed files (`bilt_identity.sql`, `lava_fans.json`) and then reset. You can also rebuild only the DB without starting the server, since the script drops its tables first: `sqlite3 mock-data/bilt_identity.db < mock-data/bilt_identity.sql`.

> The Java loader strips `--` comments and splits statements on `;`. Don't put a semicolon inside a string literal in the `.sql` file.

The automated tests (`lava-mock`, `./mvnw test`) work on temporary copies, so they never change these files.

## Switching the JSON side to MongoDB

`mongoimport --jsonArray` expects an array, so first flatten the keyed object and drop the `_comment` metadata key. Each document already has `_id` set to its `lava_fan_id`.

```bash
jq '[to_entries[] | select(.key | startswith("_") | not) | .value]' mock-data/lava_fans.json > lava_fans_array.json
mongoimport --uri "mongodb://localhost:27017" --db lava --collection fans --jsonArray --drop --file lava_fans_array.json
```

PowerShell 7 alternative to `jq`:

```powershell
(Get-Content mock-data/lava_fans.json -Raw | ConvertFrom-Json).PSObject.Properties |
  Where-Object { $_.Name -notlike '_*' } | ForEach-Object { $_.Value } |
  ConvertTo-Json -Depth 10 -AsArray | Set-Content -Encoding utf8NoBOM lava_fans_array.json
```

Use a local or throwaway MongoDB, and keep any connection string with a password in `.env` (gitignored), not in the repo. In the Java server, [`FanDocumentStore`](../lava-mock/src/main/java/com/example/lavamock/FanDocumentStore.java) is the only class that touches the JSON file, so it is the one to replace with a MongoDB-backed version.

## Running the mock LAVA MCP server

The project targets **Java 23** (`maven.compiler.release` in [pom.xml](../lava-mock/pom.xml)), so it needs JDK 23 or newer. Your system `JAVA_HOME` or `java` on PATH may point at an older JDK, so set `JAVA_HOME` in the terminal you build from. The examples below use the location IntelliJ downloads JDKs to (`~/.jdks`); change the path if your JDK 23 is installed elsewhere.

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-23.0.1"
cd lava-mock
.\mvnw.cmd test            # 19 tests: every tool for all 4 users, exchange rules, rollback; prints results
.\mvnw.cmd clean package   # builds target\lava-mock.jar (tests run too)
```

```bash
export JAVA_HOME="$HOME/.jdks/openjdk-23.0.1"
cd lava-mock && ./mvnw test && ./mvnw package
```

The first run of `mvnw` downloads Maven 3.9.16 and the dependencies.

Run the server from the repo root (it finds `mock-data/` there or in `../`). It speaks MCP over stdio:

```bash
"$JAVA_HOME/bin/java" -jar lava-mock/target/lava-mock.jar
```

Register it with Claude Code, using absolute paths:

```bash
claude mcp add lava-mock -e LAVA_DATA_DIR=/abs/path/EEG-Hack/mock-data -- "/abs/path/to/jdk/bin/java" -jar /abs/path/EEG-Hack/lava-mock/target/lava-mock.jar
```

Optional environment overrides: `LAVA_DATA_DIR` (folder holding the seed files), `LAVA_DB_PATH` (working DB), `LAVA_JSON_PATH` (working fan-document file).

**Troubleshooting:** if `mvnw` fails with "cannot find symbol" for classes that clearly exist, the VS Code Java extension probably rebuilt `target/` at the same time. Run `.\mvnw.cmd clean package`.

### Tools (all descriptions start with "SIMULATED")

| Tool | Reads/Writes | Notes |
|---|---|---|
| `get_fan_profile(lava_fan_id)` | JSON + SQL | The fan document plus team/league/pass_id |
| `get_team_offers(team)` | JSON | Case-insensitive team match, with each offer's `min_tier` |
| `get_linked_fan(bilt_member_id)` | SQL | `linked`, `not_linked` (no consent yet), or `member_not_found` |
| `link_accounts(bilt_member_id, lava_fan_id, consent_scope)` | SQL write | Scope is `profile_only`, `profile_and_checkins` or `full`. Errors: `already_linked`, `invalid_scope`, `member_not_found`, `fan_not_found` |
| `record_checkin(lava_fan_id, venue)` | JSON write + SQL | Appends a check-in and returns the offers the fan's tier qualifies for, the nearby dining partner, and `bilt_rewards` (eligible only if the fan is linked with `profile_and_checkins` or `full`) |
| `get_team_points(lava_fan_id)` | JSON + SQL, read-only | Balance, currency, tier, next tier, earn rules, 5 most recent ledger entries |
| `get_rewards_catalog(lava_fan_id)` | JSON, read-only | `affordable_now` vs `needs_more_points` (with `points_short`), plus `closest_reward` |
| `preview_exchange(lava_fan_id, team_points)` | JSON + SQL, read-only | Bilt Points they'd get today, including the rent-day bonus on the 1st, plus `blockers` |
| `exchange_team_points(bilt_member_id, lava_fan_id, team_points)` | SQL + JSON write | All or nothing. Errors: `not_linked`, `link_mismatch`, `consent_scope_excludes_exchange`, `invalid_amount`, `below_minimum`, `daily_cap_exceeded`, `insufficient_balance`, `exchange_failed` |

Tier order for offers: Single Game < Mini Plan < Season Ticket.
