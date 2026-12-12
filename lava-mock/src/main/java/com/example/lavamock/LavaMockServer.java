/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import tools.jackson.databind.json.JsonMapper;

/**
 * SIMULATED LAVA MCP server (stdio). Run: {@code java -jar lava-mock/target/lava-mock.jar}.
 *
 * <p>stdout carries the MCP protocol, so diagnostics go to stderr only.
 */
public final class LavaMockServer {

    private LavaMockServer() {}

    public static void main(String[] args) throws InterruptedException {
        JsonMapper jackson = JsonMapper.builder().build();
        McpJsonMapper mcpMapper = new JacksonMcpJsonMapper(jackson);

        DataPaths paths = DataPaths.resolve();
        LavaService service = LavaService.open(paths, jackson);

        // Exit when the client closes stdin, instead of lingering as an orphan process.
        CountDownLatch stdinClosed = new CountDownLatch(1);
        InputStream in = new FilterInputStream(System.in) {
            @Override
            public int read() throws IOException {
                return eof(super.read());
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return eof(super.read(b, off, len));
            }

            private int eof(int n) {
                if (n < 0) {
                    stdinClosed.countDown();
                }
                return n;
            }
        };

        McpSyncServer server = McpServer.sync(new StdioServerTransportProvider(mcpMapper, in, System.out))
                .serverInfo("lava-mock", "0.1.0-SIMULATED")
                .instructions("SIMULATED LAVA fan-loyalty server for a Bilt x LAVA hackathon prototype. "
                        + "All people, IDs, offers and partners are fictional mock data. Team point currencies "
                        + "and exchange rates into Bilt Points are made up.")
                .jsonMapper(mcpMapper)
                .capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(toolSpecs(service, mcpMapper, jackson))
                .build();

        System.err.println("SIMULATED LAVA mock server ready (stdio). DB=" + paths.database()
                + " JSON=" + paths.fanDocuments());
        stdinClosed.await();
        System.err.println("stdin closed, shutting down SIMULATED LAVA mock server.");
        server.closeGracefully();
        System.exit(0);
    }

    /** The nine tools (five core + four team points). Package-visible so tests can call the real handlers. */
    static List<SyncToolSpecification> toolSpecs(LavaService service, McpJsonMapper mcpMapper, JsonMapper jackson) {
        return List.of(
                tool(mcpMapper, jackson, "get_fan_profile",
                        "SIMULATED: Get a mock LAVA fan's profile document (tier, seat, concessions, "
                                + "notification prefs, check-ins, upcoming games, offers) plus team/league/pass_id.",
                        schema(Map.of("lava_fan_id", "LAVA fan ID, e.g. LVA-2001")),
                        a -> service.getFanProfile(a.get("lava_fan_id"))),
                tool(mcpMapper, jackson, "get_team_offers",
                        "SIMULATED: List mock team-specific perks (parking, concession discounts, ...) "
                                + "with the minimum LAVA tier for each. Team match is case-insensitive.",
                        schema(Map.of("team", "Team name, e.g. Miami Heat")),
                        a -> service.getTeamOffers(a.get("team"))),
                tool(mcpMapper, jackson, "get_linked_fan",
                        "SIMULATED: Look up which LAVA fan account a Bilt member has linked (from the SQL "
                                + "identity_links table). Returns status not_linked if the member has not consented.",
                        schema(Map.of("bilt_member_id", "Bilt member ID, e.g. BLT-1001")),
                        a -> service.getLinkedFan(a.get("bilt_member_id"))),
                tool(mcpMapper, jackson, "link_accounts",
                        "SIMULATED: Record a Bilt member's consent to link their LAVA fan account (inserts "
                                + "into SQL identity_links). Call only after the member has explicitly agreed. "
                                + "consent_scope: profile_only | profile_and_checkins | full.",
                        """
                        {"type":"object","properties":{
                          "bilt_member_id":{"type":"string","description":"Bilt member ID, e.g. BLT-1004"},
                          "lava_fan_id":{"type":"string","description":"LAVA fan ID, e.g. LVA-2004"},
                          "consent_scope":{"type":"string","enum":["profile_only","profile_and_checkins","full"],
                            "description":"What the member agreed to share"}},
                         "required":["bilt_member_id","lava_fan_id","consent_scope"],
                         "additionalProperties":false}""",
                        a -> service.linkAccounts(a.get("bilt_member_id"), a.get("lava_fan_id"), a.get("consent_scope"))),
                tool(mcpMapper, jackson, "record_checkin",
                        "SIMULATED: Record a mock game-day check-in for a LAVA fan at a venue. Appends to the "
                                + "fan's JSON document and returns the offers their tier qualifies for, the nearby "
                                + "Bilt dining partner (from SQL), and whether Bilt rewards apply given consent.",
                        """
                        {"type":"object","properties":{
                          "lava_fan_id":{"type":"string","description":"LAVA fan ID, e.g. LVA-2001"},
                          "venue":{"type":"string","description":"Venue name, e.g. Kaseya Center"}},
                         "required":["lava_fan_id","venue"],
                         "additionalProperties":false}""",
                        a -> service.recordCheckin(a.get("lava_fan_id"), a.get("venue"))),
                tool(mcpMapper, jackson, "get_team_points",
                        "SIMULATED: Read-only. Get a mock LAVA fan's team points in their team's own MADE-UP "
                                + "currency (HeatPoints, MavsPoints, KnicksPoints, LakersPoints): balance, lifetime "
                                + "earned, team tier and next tier, the team's earn rules, and the most recent ledger "
                                + "entries (earn / redeem / exchange), newest first.",
                        schema(Map.of("lava_fan_id", "LAVA fan ID, e.g. LVA-2001")),
                        a -> service.teamPoints().getTeamPoints(a.get("lava_fan_id"))),
                tool(mcpMapper, jackson, "get_rewards_catalog",
                        "SIMULATED: Read-only. List a mock LAVA fan's team rewards (made-up point costs), "
                                + "split into affordable_now and needs_more_points (with points_short), plus the "
                                + "closest reward they can't afford yet.",
                        schema(Map.of("lava_fan_id", "LAVA fan ID, e.g. LVA-2001")),
                        a -> service.teamPoints().getRewardsCatalog(a.get("lava_fan_id"))),
                tool(mcpMapper, jackson, "preview_exchange",
                        "SIMULATED: Read-only, changes nothing. Show how many Bilt Points a fan would get for "
                                + "team_points at the team's MADE-UP exchange rate today, including the rent-day "
                                + "bonus if today (UTC) is the 1st of the month. Also lists blockers (not_linked, "
                                + "consent scope, minimum, daily cap, balance) so you can tell the fan before they "
                                + "try. Points are whole numbers; leftovers that don't make a full Bilt Point are "
                                + "not used.",
                        """
                        {"type":"object","properties":{
                          "lava_fan_id":{"type":"string","description":"LAVA fan ID, e.g. LVA-2001"},
                          "team_points":{"type":"integer","minimum":1,"description":"Team points to convert, e.g. 2000"}},
                         "required":["lava_fan_id","team_points"],
                         "additionalProperties":false}""",
                        a -> service.teamPoints().previewExchange(a.get("lava_fan_id"), a.getWholeNumber("team_points"))),
                tool(mcpMapper, jackson, "exchange_team_points",
                        "SIMULATED: WRITE. Convert a fan's team points into Bilt Points at the team's MADE-UP "
                                + "rate. Requires the Bilt member to be linked to this LAVA fan with consent_scope "
                                + "full (covers offers and checkout). Checks the minimum, the daily cap and the "
                                + "balance, then deducts team points (JSON ledger) and records the exchange and "
                                + "credits Bilt Points (SQL), all or nothing. Call preview_exchange first and confirm "
                                + "with the member.",
                        """
                        {"type":"object","properties":{
                          "bilt_member_id":{"type":"string","description":"Bilt member ID, e.g. BLT-1001"},
                          "lava_fan_id":{"type":"string","description":"LAVA fan ID, e.g. LVA-2001"},
                          "team_points":{"type":"integer","minimum":1,"description":"Team points to convert, e.g. 2000"}},
                         "required":["bilt_member_id","lava_fan_id","team_points"],
                         "additionalProperties":false}""",
                        a -> service.teamPoints().exchangeTeamPoints(a.get("bilt_member_id"), a.get("lava_fan_id"),
                                a.getWholeNumber("team_points"))));
    }

    private static SyncToolSpecification tool(McpJsonMapper mcpMapper, JsonMapper jackson, String name,
            String description, String inputSchema, Function<Args, Map<String, Object>> body) {
        Tool tool = Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(mcpMapper, inputSchema)
                .build();
        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> toResult(jackson, invoke(body, request)))
                .build();
    }

    private static Map<String, Object> invoke(Function<Args, Map<String, Object>> body, CallToolRequest request) {
        try {
            return body.apply(new Args(request.arguments()));
        } catch (MissingArgument e) {
            return LavaService.error("missing_argument", e.getMessage());
        } catch (InvalidAmount e) {
            return LavaService.error("invalid_amount", e.getMessage());
        } catch (RuntimeException e) {
            return LavaService.error("internal_error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static CallToolResult toResult(JsonMapper jackson, Map<String, Object> payload) {
        return CallToolResult.builder()
                .addTextContent(jackson.writerWithDefaultPrettyPrinter().writeValueAsString(payload))
                .structuredContent(payload)
                .isError("error".equals(payload.get("status")))
                .build();
    }

    /** JSON Schema for tools whose arguments are all required strings. */
    private static String schema(Map<String, String> stringArgs) {
        StringBuilder props = new StringBuilder();
        StringBuilder required = new StringBuilder();
        stringArgs.forEach((name, desc) -> {
            if (props.length() > 0) {
                props.append(',');
                required.append(',');
            }
            props.append('"').append(name).append("\":{\"type\":\"string\",\"description\":\"")
                    .append(desc).append("\"}");
            required.append('"').append(name).append('"');
        });
        return "{\"type\":\"object\",\"properties\":{" + props + "},\"required\":[" + required
                + "],\"additionalProperties\":false}";
    }

    /** Typed view of tool arguments. */
    record Args(Map<String, Object> raw) {
        String get(String key) {
            Object value = raw == null ? null : raw.get(key);
            if (value == null || value.toString().isBlank()) {
                throw new MissingArgument(key + " is required");
            }
            return value.toString().trim();
        }

        /** A required whole number (e.g. 2000 or "2000"). Fractions and non-numbers are rejected. */
        long getWholeNumber(String key) {
            String text = get(key);
            try {
                return new BigDecimal(text).longValueExact();
            } catch (NumberFormatException | ArithmeticException e) {
                throw new InvalidAmount(key + " must be a whole number, got " + text);
            }
        }
    }

    static final class MissingArgument extends RuntimeException {
        MissingArgument(String message) {
            super(message);
        }
    }

    static final class InvalidAmount extends RuntimeException {
        InvalidAmount(String message) {
            super(message);
        }
    }
}
