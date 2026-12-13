# Sports retrieval validation · 2026-12-12

The initial checks used the old collector and a temporary Spring HTTP server with copied demo seeds. The Java migration checks are below. Results are a snapshot. Repeating a schedule query later can change statuses and link counts.

| Source | Live check | Evidence and limits |
|---|---|---|
| BALLDONTLIE NBA | 84 games for December 5–18, 29 finals and 55 scheduled | Matched the [Wizards 115–112 Knicks](https://www.nba.com/game/0022601208-wizards-vs-knicks-new-york-ny-12-06-2026) and [Heat 139–89 Cavaliers](https://www.nba.com/game/cle-vs-mia-0022601220) against NBA recaps. The four configured home arenas remain assumptions. |
| MLB Stats | 15 games July 4, 2026 | Twins 11–4 Yankees matched the [league scoreboard](https://www.mlb.com/schedule/2026-07-04). No links for completed games. |
| Official NBA directory | 30 distinct team pages, 55 scheduled game links | Checked the Knicks, Heat, Lakers and Mavericks landing pages. Each response used its home team, team scope and unknown availability. |
| Official MLB directory | 30 distinct team pages | In a separate database 35 scheduled games April 1–3, 2027 received 35 team links. Checked the Yankees destination. |
| Arena pages | Dallas 23 and Miami 20 concession entries, one MSG amenity and one LA guest services entry | These are extracted counts, not verified complete venue inventories. |
| NYC Open Data | 30 food candidates each at MSG and Yankee Stadium | Distances sorted and within 800 m. No opening or reservation guarantee. |
| Geoapify | Fixture only | No key configured. The public NYC fallback was used. |

All 99 game details in the main test window were read through Spring. The four fan schedules returned only their team's games. GET /events returned four upcoming mapped games. All five venue lookups succeeded. Both databases passed SQLite integrity and foreign-key checks. The link count checks do not verify every destination page or seat availability.

## Java migration checks

The packaged LAVA jar reproduced the 99 game IDs from the original windows. One NBA fixture changed from scheduled to in progress between imports. The new run attached 54 official links to 54 scheduled games. The MLB April 2027 window produced 35 links for 35 games in a scratch cache. All four venue guide counts and both NYC restaurant counts matched the prior import. Geoapify remains fixture-only.

The standalone MCP server exposed seven tools. Calls to get_fan_profile returned separate public schedules for all four fictional profiles. The working fan JSON remained byte-identical to its seed. See [instructions](../../lava-mock/SPORTS.md) for setup.

## Authenticated String validation · 2026-12-12

The Java jar reported a successful String fetch for all six public HTML sources. There was no keyless fallback. Existing game snapshots were held constant for comparison. The validation compared parsed JSON, including names, locations, sections and URLs, against direct imports.

| Source | Result |
|---|---|
| Kaseya Center | 20 concession records |
| American Airlines Center | 23 concession records |
| Madison Square Garden | 1 Wi-Fi amenity |
| Crypto.com Arena | 1 guest-services record covering two aisles |
| NBA Tickets | 30 directory destinations, 54 scheduled games mapped to 26 home-team pages |
| MLB Tickets | 30 directory destinations, 35 scheduled games mapped to 15 home-team pages |

All 45 guide facts and 89 game-to-team links matched. Each ticket record had the correct home team, HTTPS destination, team scope, unknown availability and no price. These checks cover directory parsing and matching. They do not verify each destination or individual seat inventory. The four guide snapshots and NBA links were applied to the working cache. April 2027 MLB results stayed in a scratch database.

SQLite integrity and foreign-key checks passed. All four profiles returned team-specific public games through the packaged MCP server with unchanged fictional documents. These checks reused schedules and dining data. String only handled ticket directories and venue pages.

## Reproduction windows

Run from the repository root after building the jar and configuring the NBA key. Choose a separate scratch database for validation.

```bash
export SPORTS_DB_PATH="$PWD/lava-mock/validation.db"
java -jar lava-mock/target/lava-mock.jar collect nba tickets --start 2026-12-05 --end 2026-12-18
java -jar lava-mock/target/lava-mock.jar collect mlb tickets --league MLB --start 2026-07-04 --end 2026-07-04
java -jar lava-mock/target/lava-mock.jar collect mlb tickets --league MLB --start 2027-04-01 --end 2027-04-03
java -jar lava-mock/target/lava-mock.jar collect guide food
java -jar lava-mock/target/lava-mock.jar collect food --venue mlb-3313
unset SPORTS_DB_PATH
```
