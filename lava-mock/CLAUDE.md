# CLAUDE.md: `lava-mock/` (LAVA sports retrieval and simulated loyalty, Java 23)

> A mock LAVA fan-loyalty MCP server for the Bilt × LAVA hackathon prototype. It serves the fictional data in [`../mock-data/`](../mock-data/CLAUDE.md). The full contract is in [`.spec.md`](.spec.md).

## Build & test
This needs **JDK 23+**. The machine's default `JAVA_HOME` may point at an older JDK, so set it per shell:
```bash
export JAVA_HOME="$HOME/.jdks/openjdk-23.0.1"      # PowerShell: $env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-23.0.1"
./mvnw test             # 20 tests (6 core + 2 venue limit + 3 team points + 5 partner earnings + 4 game-day context); prints every tool result for all 4 users
./mvnw clean package    # -> target/lava-mock.jar (clean avoids clashing with the VS Code Java extension's own build)
```
Run it from the repo root with `"$JAVA_HOME/bin/java" -jar lava-mock/target/lava-mock.jar` (MCP over stdio).

## Rules (non-negotiable)
1. **Label simulated fan data and imported public data separately.**
   - Every tool description starts with `SIMULATED:`.
   - Label fictional files with `SIMULATED / MOCK DATA`. Imported games carry sample=false, source and retrieval time. They imply no ticket ownership.
   - Every result includes `data_notice`.
2. **stdout carries the MCP protocol.** Never print to `System.out` in `src/main`. Use `System.err` or slf4j (slf4j-simple writes to stderr). The only allowed use of `System.out` is passing it to `StdioServerTransportProvider` in `LavaMockServer.main`.
3. **Public sports retrieval belongs here.** The explicit `collect` mode can access sports APIs, public venue guides and official ticket directories. Read credentials only from environment or local ignored .env, never from source or fan data. Never send fan information, log keys or write keys to SQLite. Normal MCP calls read local snapshots without network. Bilt account access, OAuth and Checkout remain in Spring.
4. **Seeds stay read-only.**
   - Write simulated data only to the working files (`bilt_identity.db`, `lava_fans.local.json`) and never the tracked seeds in `mock-data/`.
   - Only `IdentityStore` touches identity SQL and only `FanDocumentStore` handles fan JSON. Public snapshots use the separate sports.db.
5. **Result envelope.**
   - Tools return `Map<String,Object>` with `status` (`ok` / `linked` / `not_linked` / `error`), plus `reason` and `message` on errors.
   - Only `error` sets `isError`.
   - Add new error reasons to the `.spec.md` table.
6. **Consent is enforced.**
   - Linking goes through `link_accounts` only.
   - Bilt-side rewards in `record_checkin` require scope `profile_and_checkins` or `full`.
   - Don't bypass these checks.
7. **Tests use temp copies.** `AllUsersToolRunTest` copies the seeds into a `@TempDir`. Test MCP handlers through `LavaMockServer.toolSpecs(...)`. Test collection with synthetic HTTP responses and temporary SQLite files.
8. **Dependencies.**
   - The MCP SDK brings Jackson **3** (`tools.jackson.*`). Don't add Jackson 2 (`com.fasterxml.jackson.databind`).
   - Keep `maven.compiler.release` at 23 unless the team decides otherwise. The backend's docs say Java 17, so align them before merging.
9. **Loyalty programs stay separate.**
   - Team points buy only that team's rewards. Bilt Points and Bilt rewards apply only to Bilt.
   - Never add an exchange, conversion or transfer between them, or a rate for one.
   - Points are whole numbers (`long`). Team currencies and rules are made up, and their docs must say so.

## After every change here
1. Update [`.spec.md`](.spec.md) so it matches the code: tool table, function index, env vars and gaps. Also update the date.
2. If the data contract changed, update [`../mock-data/.spec.md`](../mock-data/.spec.md) and [`../mock-data/README.md`](../mock-data/README.md).
3. Run `./mvnw clean package` with JDK 23 and make sure all tests pass before reporting done.
