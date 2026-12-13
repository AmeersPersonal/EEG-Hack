/* LAVA's real public data importer. SIMULATED / MOCK DATA remains offline. */
package com.example.lavamock.sports.importer;

import com.example.lavamock.sports.SportsPaths;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;

/** Explicit command mode on the existing LAVA jar. No MCP or identity store startup. */
public final class SportsImport {
    static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * How String Fetch was used by the last import run in this JVM: "not run", "direct (--direct)",
     * "keyed", "keyless", or one of those followed by ", fell back to direct (keyless quota)".
     * Never contains a key.
     */
    public static volatile String lastStringMode = "not run";

    /** The String mode the environment or lava-mock/.env selects: "keyed" or "keyless". No key is returned. */
    public static String configuredStringMode() {
        return key(loadEnv(), "STRING_API_KEY").isBlank() ? "keyless" : "keyed";
    }

    /** Whether BALLDONTLIE_API_KEY is set (NBA schedules). The key itself is never returned. */
    public static boolean nbaKeyConfigured() {
        return !key(loadEnv(), "BALLDONTLIE_API_KEY").isBlank();
    }

    private static Properties loadEnv() {
        var props = new Properties();
        try {
            var env = SportsPaths.module().resolve(".env");
            if (Files.exists(env)) {
                try (var reader = Files.newBufferedReader(env)) { props.load(reader); }
            }
        } catch (Exception unreadable) {
            // Environment variables still apply.
        }
        return props;
    }

    public static int run(String[] args) {
        try {
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            LocalDate start = today.minusDays(7), end = today.plusDays(30);
            var tasks = new LinkedHashSet<String>();
            var venues = new LinkedHashSet<String>();
            boolean direct = false;
            String league = "NBA";
            Path db = SportsPaths.database(System.getenv("SPORTS_DB_PATH"));
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "nba","mlb","tickets","guide","food","demo" -> tasks.add(args[i]);
                    case "--direct" -> direct = true;
                    case "--venue" -> venues.add(args[++i]);
                    case "--league" -> league = args[++i].toUpperCase(Locale.ROOT);
                    case "--start" -> start = LocalDate.parse(args[++i]);
                    case "--end" -> end = LocalDate.parse(args[++i]);
                    case "--db" -> db = Path.of(args[++i]);
                    default -> throw new IllegalArgumentException();
                }
            }
            if (tasks.isEmpty() || !VenuePages.DIRECTORIES.containsKey(league)
                    || end.isBefore(start) || end.isAfter(start.plusDays(60))
                    || db.getFileName().toString().equals("bilt_identity.db")) throw new IllegalArgumentException();
            var props = loadEnv();
            List<JsonNode> arenas;
            try (var stream = SportsImport.class.getResourceAsStream("/venues.json")) {
                arenas = JSON.readValue(stream, new TypeReference<>() {});
            }
            var jobs = new ArrayList<String>();
            for (String task : tasks) {
                if (task.equals("guide") || task.equals("food")) {
                    Collection<String> ids = venues;
                    if (ids.isEmpty()) ids = task.equals("guide")
                            ? arenas.stream().map(v -> v.get("id").asString()).toList() : List.of("us-nyc-msg");
                    for (String id : ids) jobs.add(task+":"+id);
                } else jobs.add(task);
            }
            int exit = 0;
            String stringKey = key(props,"STRING_API_KEY");
            var http = new SportsHttp(stringKey, direct);
            lastStringMode = direct ? "direct (--direct)" : stringKey.isBlank() ? "keyless" : "keyed";
            System.err.println("String Fetch mode: " + lastStringMode);
            String lastSchedule = jobs.stream().filter(j -> j.equals("nba") || j.equals("mlb"))
                    .reduce((a, b) -> b).orElse(null);
            try (var writer = new SportsWriter(db, arenas)) {
                for (String job : jobs) {
                    long now = Instant.now().getEpochSecond();
                    try {
                        int count = switch (job) {
                            case "nba" -> writer.games(Schedules.nba(http,start,end,key(props,"BALLDONTLIE_API_KEY"),arenas),now);
                            case "mlb" -> writer.games(Schedules.mlb(http,start,end),now);
                            case "demo" -> writer.demoGames(today, today.plusDays(30), now, true);
                            case "tickets" -> {
                                String html = http.page(VenuePages.DIRECTORIES.get(league));
                                yield writer.tickets(league,start,end,VenuePages.directory(league,html),
                                        VenuePages.fromPrices(league,html),now);
                            }
                            default -> {
                                String id = job.substring(job.indexOf(':')+1);
                                if (job.startsWith("food:")) {
                                    var place = writer.lookup(id);
                                    yield writer.enrich(id,"food",Dining.nearby(http,place,today,key(props,"GEOAPIFY_API_KEY")),now);
                                }
                                // Only packaged, reviewed guide addresses may be fetched.
                                String url = arenas.stream().filter(v -> v.get("id").asString().equals(id))
                                        .findFirst().orElseThrow().get("source").asString();
                                var facts = VenuePages.guide(id,http.page(url));
                                yield writer.enrich(id,"guide",JSON.valueToTree(Map.of("source",url,"items",facts)),now);
                            }
                        };
                        writer.finish(job,count,now);
                        System.err.println(job+" "+count+" records");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return 1;
                    } catch (Exception e) {
                        writer.finish(job,-1,now);
                        // Do not log provider payloads, URLs or keys.
                        System.err.println(job+" failed ("+e.getClass().getSimpleName()+")");
                        exit = 1;
                    }
                    if (job.equals(lastSchedule)) {
                        // No real games in range (off-season, no key): seed labeled SIMULATED demo games.
                        try {
                            int demo = writer.demoGames(today, end, now, false);
                            writer.finish("demo-games", demo, now);
                            if (demo > 0) System.err.println("No scheduled games in range; seeded " + demo
                                    + " SIMULATED demo games");
                        } catch (Exception e) {
                            writer.finish("demo-games", -1, now);
                            System.err.println("demo-games failed ("+e.getClass().getSimpleName()+")");
                        }
                    }
                }
            }
            if (http.fellBack()) lastStringMode += ", fell back to direct (keyless quota)";
            return exit;
        } catch (Exception e) {
            System.err.println("Import setup failed ("+e.getClass().getSimpleName()+"). "
                    +"collect nba|mlb|tickets|guide|food|demo [--league NBA|MLB] [--venue ID] "
                    +"[--start YYYY-MM-DD --end YYYY-MM-DD] [--db PATH] [--direct]");
            return 2;
        }
    }

    private static String key(Properties props, String name) {
        String value = System.getenv().getOrDefault(name,props.getProperty(name,"")).strip();
        if (value.length() >= 2 && (value.startsWith("'") || value.startsWith("\""))
                && value.charAt(0) == value.charAt(value.length()-1)) return value.substring(1,value.length()-1);
        return value;
    }
}
