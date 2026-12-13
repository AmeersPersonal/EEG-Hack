# LAVA public sports data

One Java 23+ module owns the sports collector, the local SQLite catalog and the simulated fan service. No separate server or Python installation is needed. The existing Spring HTTP routes read the same catalog. The Spring backend also runs this importer once in the background on startup (`SPORTS_REFRESH_ON_STARTUP`, default true) and on `POST /sports/refresh`, for local testing. See backend/src/main/java/backend/sports/.spec.md.

## Run from the repository root

```bash
(cd lava-mock && bash mvnw clean package)
java -jar lava-mock/target/lava-mock.jar collect nba tickets guide food
```

For NBA schedules, put BALLDONTLIE_API_KEY in lava-mock/.env using [.env.example](.env.example) as a template. Environment variables override that file. No need to source it. Leave GEOAPIFY_API_KEY blank for the NYC public restaurant fallback. No Ticketmaster key is needed. Keep both credentials out of the repository.

For a keyless historical example, run the following commands.

```bash
java -jar lava-mock/target/lava-mock.jar collect mlb --start 2026-07-04 --end 2026-07-04
java -jar lava-mock/target/lava-mock.jar collect food --venue mlb-3313
```

To run the normal MCP server, omit collect and all arguments. This path reads local data only. The existing get_fan_profile tool adds public_schedule when the catalog exists. It uses the simulated fan's team and league to find imported games from yesterday through 30 days ahead. Each game includes its source and freshness. The original document.upcoming_games, seats, passes, points and check-ins remain fictional and unchanged. No team schedule implies attendance.

## String Web Access

The guide and tickets jobs check each publisher’s robots.txt directly, then send only its public page URL and the JSON format to [String Fetch](https://docs.usestring.ai/fetch/overview). LAVA validates the destination status and extracts ticket links and venue facts from the returned HTML. League schedules, restaurant queries, fan identities and other API keys stay out of these requests. Only parsed facts and the original source URL are saved.

To use a key, add `STRING_API_KEY` to lava-mock/.env or export it in the shell. [String authentication](https://docs.usestring.ai/get-started/authentication) allows a limited keyless mode when blank. Successful fetches print the publisher host to stderr. A keyless quota exhaustion switches the remaining HTML requests in that run to direct mode with a warning. Authentication errors, rejected destination responses and parser failures fail that task. String POSTs are not retried automatically.

```bash
java -jar lava-mock/target/lava-mock.jar collect guide --venue us-nyc-msg
java -jar lava-mock/target/lava-mock.jar collect tickets --league NBA
java -jar lava-mock/target/lava-mock.jar collect guide --direct
```

Use --direct to skip String for one run. Tickets requires imported schedules for the selected dates. The website parsers and SQLite schema are the same in both modes.

## Commands

Tasks run in argument order. Set --start and --end to inclusive YYYY-MM-DD dates (default UTC today −7 through +30, maximum 61 days). Use --db PATH for one import or set SPORTS_DB_PATH in both processes to the same absolute path. The default cache is lava-mock/sports.db. Run from the repo root or either Maven module.

| Task | Result |
|---|---|
| nba | [BALLDONTLIE](https://nba.balldontlie.io/) games with cursor pagination. Four configured home arenas are assumptions. Other venues can be unknown. |
| mlb | [MLB](https://statsapi.mlb.com/api/v1/schedule?sportId=1&date=2026-07-04) games with stadium and time zone data when available. |
| tickets | Read [NBA](https://nbatickets.nba.com/) or [MLB](https://www.mlb.com/tickets) team pages after schedule import. Use --league MLB for baseball. Only scheduled home-team matches receive links. A team page gives no seat, price or availability guarantee. |
| guide | Parse all four [reviewed arena guides](src/main/resources/venues.json). Miami and Dallas have concessions, MSG has an amenity and LA has guest services. Pass --venue us-dal-aac to select one. |
| demo | 40 SIMULATED demo games, 8 per league (NBA, MLB, NFL, NHL, MLS) in different states, for testing trips. No network. |
| food | Defaults to us-nyc-msg. Repeat --venue for additional locations. [NYC inspection data](https://data.cityofnewyork.us/resource/43nn-pn8j.json) supports MSG, Yankee Stadium and Citi Field. Optional [Geoapify](https://apidocs.geoapify.com/docs/places/) supports other venues with coordinates. Preserve attribution. |

Each task or venue commits independently. Failures roll back the affected task, remaining tasks continue and the command exits nonzero. Inspect the runs table for outcomes. Use the same range to refresh games by ID. Deleted games are not automatically purged. No recurring scheduler runs; the backend refreshes once per start. Refresh links daily, guides weekly and scores during games as provider budgets permit.

## Prices (SIMULATED)

Every imported game gets a deterministic SIMULATED ticket price in the `prices` table (`price_source` simulated, or scraped with the directory URL when the page shows a visible "from $X"). Guide imports add simulated concession and lounge-pass prices. All are labeled `simulated: true`, are in USD, and are never Bilt prices. `collect demo` writes 40 SIMULATED demo games from [demo-games.json](src/main/resources/demo-games.json): 8 per league (NBA, MLB, NFL, NHL, MLS), each league in 8 states, dated from today so they never go stale. Without `demo`, they are written only when no real scheduled game is in range (off-season or no BALLDONTLIE key). Run `tickets` (and `tickets --league MLB`) after `demo` to link official team pages to the NBA and MLB demo games. The String mode (keyed, keyless, direct, fell back) is printed at the start of each run and shown in the backend's GET /sports/refresh.

## Consumers

- LAVA's SportsCatalog reads game lists, venue facts, dining and game details directly from SQLite. Only the import command has the networking dependencies.
- Existing Spring routes include GET /sports/games?league=NBA&team=Miami%20Heat, /sports/games/{id}, /sports/venues/{id}, /demo/fans/LVA-2003/games and /events. Dates use the venue zone when known. Missing start means TBD. An unavailable cache yields 503 on sports queries. Legacy /events falls back to labeled examples.
- Example after the historical import: GET /sports/games/mlb-823526 includes the Yankees game and nearby food. Distance is approximate straight-line distance within 800 m, up to 30 candidates. Current opening hours and table availability need separate checks.
- In-progress scores become stale after two minutes, other games after one day and venue enrichment after a week. Ticket URLs expire after 24 hours. Use “View team tickets” as the link text.

See [validation results](../docs/sports/VALIDATION.md) and the [module spec](.spec.md).
