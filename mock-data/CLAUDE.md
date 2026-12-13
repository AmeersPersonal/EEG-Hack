# CLAUDE.md: `mock-data/` (SIMULATED seed data)

> Seed data for the Bilt × LAVA hackathon prototype. Everything here is **fictional**. It is read by the mock LAVA MCP server in [`../lava-mock/`](../lava-mock/CLAUDE.md).

## Rules (non-negotiable)
1. **Simulated data only.**
   - Use fictional names and `@example.com` emails only.
   - Never add real people, real member data, tokens, keys, passwords or connection strings.
   - Keep the `SIMULATED` header in `bilt_identity.sql` and the `_comment` key in `lava_fans.json`.
2. **Seeds are read-only at runtime.** `bilt_identity.sql` and `lava_fans.json` change only when the seed data is intentionally edited. Never commit the generated `bilt_identity.db` or `lava_fans.local.json` (both are gitignored).
3. **Keep SQL and JSON in sync.**
   - Shared key: a new fan needs a `lava_fans` row *and* a JSON document with the same `lava_fan_id` and `_id`.
   - Home venues: each one needs a matching `dining_partners.venue`.
4. **Keep the demo states.** BLT-1004 / LVA-2004 (Los Angeles) stays **unlinked**. Each team keeps one offer per tier (`Single Game`, `Mini Plan`, `Season Ticket`). The tests depend on both.
5. **SQL loader limits.** Never put a `;` inside a string literal or after `--` on a line you want kept. The loader strips `--` comments and splits on `;`. Keep `DROP TABLE IF EXISTS` (child → parent order) so the script can be run again.
6. **Shape variety in JSON is intentional.** Don't normalize the per-fan extra fields away. They show why this side is NoSQL.

## After editing anything here
1. Update [`.spec.md`](.spec.md) (seed tables, contracts, gaps) and [`README.md`](README.md) if the user-facing info changed.
2. Delete the generated `bilt_identity.db` and `lava_fans.local.json` so the server rebuilds them from the new seeds.
3. Run the tests from `lava-mock/` with JDK 23:
   ```bash
   export JAVA_HOME="$HOME/.jdks/openjdk-23.0.1"
   cd lava-mock && ./mvnw test
   ```
   If you changed counts (users, links, offers per tier), update the assertions in `AllUsersToolRunTest`.
