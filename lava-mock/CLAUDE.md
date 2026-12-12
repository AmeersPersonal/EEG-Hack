# CLAUDE.md: `lava-mock/` (SIMULATED LAVA MCP server, Java 23)

> A mock LAVA fan-loyalty MCP server for the Bilt × LAVA hackathon prototype. It serves the fictional data in [`../mock-data/`](../mock-data/CLAUDE.md). The full contract is in [`.spec.md`](.spec.md).

## Build & test
This needs **JDK 23+**. The machine's default `JAVA_HOME` may point at an older JDK, so set it per shell:
```bash
export JAVA_HOME="$HOME/.jdks/openjdk-23.0.1"      # PowerShell: $env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-23.0.1"
./mvnw test             # 19 tests (6 core + 13 team points); prints every tool result for all 4 users
./mvnw clean package    # -> target/lava-mock.jar (clean avoids clashing with the VS Code Java extension's own build)
```
Run it from the repo root with `"$JAVA_HOME/bin/java" -jar lava-mock/target/lava-mock.jar` (MCP over stdio).

## Rules (non-negotiable)
1. **Keep it labelled SIMULATED.**
   - Every tool description starts with `SIMULATED:`.
   - Every file header carries the `SIMULATED / MOCK DATA` comment.
   - Every result includes `data_notice`.
2. **stdout carries the MCP protocol.** Never print to `System.out` in `src/main`. Use `System.err` or slf4j (slf4j-simple writes to stderr). The only allowed use of `System.out` is passing it to `StdioServerTransportProvider` in `LavaMockServer.main`.
3. **No secrets, no network.** This module only reads and writes local files. Real Bilt/LAVA calls, OAuth and Checkout belong in the Spring `backend/` (branch `origin/backend`), never here.
4. **Seeds stay read-only.**
   - Write only the working files (`bilt_identity.db`, `lava_fans.local.json`) and never the tracked seeds in `mock-data/`.
   - Only `IdentityStore` touches SQL, and only `FanDocumentStore` touches JSON.
5. **Result envelope.**
   - Tools return `Map<String,Object>` with `status` (`ok` / `linked` / `not_linked` / `error`), plus `reason` and `message` on errors.
   - Only `error` sets `isError`.
   - Add new error reasons to the `.spec.md` table.
6. **Consent is enforced.**
   - Linking goes through `link_accounts` only.
   - Bilt-side rewards in `record_checkin` require scope `profile_and_checkins` or `full`.
   - `exchange_team_points` requires the member linked to that exact fan with scope `full` (`TeamPointsService.EXCHANGE_SCOPES`).
   - Don't bypass these checks.
7. **Tests use temp copies.** `AllUsersToolRunTest` copies the seeds into a `@TempDir`. New tests must do the same and call handlers through `LavaMockServer.toolSpecs(...)`.
8. **Dependencies.**
   - The MCP SDK brings Jackson **3** (`tools.jackson.*`). Don't add Jackson 2 (`com.fasterxml.jackson.databind`).
   - Keep `maven.compiler.release` at 23 unless the team decides otherwise. The backend's docs say Java 17, so align them before merging.
9. **Team points.**
   - Points math uses whole numbers only: `long`, floor division and `Math.*Exact`. Never use `double`.
   - Exchanges stay all or nothing through `IdentityStore.recordExchange`: one SQL transaction, with the JSON write in its `beforeCommit` hook.
   - "Today" (daily cap, rent day) comes from the injected `Clock`, in UTC.
   - Rates and currencies are made up, and their docs must say so.

## After every change here
1. Update [`.spec.md`](.spec.md) so it matches the code: tool table, function index, env vars and gaps. Also update the date.
2. If the data contract changed, update [`../mock-data/.spec.md`](../mock-data/.spec.md) and [`../mock-data/README.md`](../mock-data/README.md).
3. Run `./mvnw clean package` with JDK 23 and make sure all tests pass before reporting done.
