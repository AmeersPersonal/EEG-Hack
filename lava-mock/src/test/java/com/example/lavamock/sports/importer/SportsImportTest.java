/* SIMULATED / MOCK DATA for deterministic public sports provider tests. */
package com.example.lavamock.sports.importer;

import com.example.lavamock.sports.SportsCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import static com.example.lavamock.sports.importer.SportsImport.JSON;
import static org.junit.jupiter.api.Assertions.*;

class SportsImportTest {
    @TempDir Path tmp;
    private final LocalDate day = LocalDate.parse("2026-12-12");
    private final JsonNode arena = JSON.readTree("""
            {"id":"us-nyc-msg","team":"New York Knicks","venue":"Garden","city":"New York",
             "zone":"America/New_York","lat":40.7505,"lon":-73.9934}
            """);
    private final ObjectNode row = (ObjectNode) JSON.readTree("""
            {"id":123,"season":2026,"status":"8 PM","status_state":"scheduled",
             "home_team":{"full_name":"New York Knicks"},"visitor_team":{"full_name":"Miami Heat"},
             "date":"2026-12-12","datetime":"2026-12-13T01:00:00Z","home_team_score":0,"visitor_team_score":0}
            """);

    private SportsHttp stub(JsonNode... responses) {
        return new SportsHttp("", false) {
            int index;
            @Override JsonNode json(String url, Map<String,String> params, String key) {
                return responses[index++];
            }
        };
    }

    private Schedules.Fixture nba() throws Exception {
        var page = JSON.createObjectNode();
        page.putArray("data").add(row);
        page.putObject("meta");
        return Schedules.nba(stub(page),day,day,"fixture",List.of(arena)).getFirst();
    }

    @Test void scheduleCorrectionsInvalidateLinksAndRollbackPreservesData() throws Exception {
        Path file = tmp.resolve("sports.db");
        var reader = new SportsCatalog(file);
        var now = Instant.now().getEpochSecond();
        try (var writer = new SportsWriter(file,List.of(arena))) {
            var scheduled = nba();
            assertEquals("2026-12-12T20:00:00-05:00",scheduled.game().get("startLocal").asString());
            assertTrue(scheduled.game().get("homeScore").isNull());
            writer.games(List.of(scheduled),now);
            writer.finish("nba",1,now);
            var links = Map.of("Knicks","https://www.nba.com/knicks/tickets");
            assertEquals(1,writer.tickets("NBA",day,day,links,now));
            writer.finish("tickets",1,now);
            assertEquals(links.get("Knicks"),reader.games(day,day,"NBA","New York Knicks")
                    .getFirst().get("teamTicketUrl"));
            row.put("status_state","final").put("home_team_score",94);
            writer.games(List.of(nba()),now);
            writer.finish("nba",-1,now);
            assertEquals("scheduled",reader.detail("nba-123").get("status"));
            writer.games(List.of(nba()),now);
            row.put("home_team_score",95);
            writer.games(List.of(nba()),now);
            writer.finish("nba",1,now);
            assertEquals(1,reader.games(day,day,null,null).size());
            assertEquals(95,reader.detail("nba-123").get("homeScore"));
            assertEquals(List.of(),reader.detail("nba-123").get("tickets"));
        }
    }

    @Test void neutralTbdAndStatus() throws Exception {
        for (String state : List.of("scheduled","delayed","canceled","suspended","postponed","in_progress")) {
            row.put("status_state",state).put("neutral_site",true).putNull("datetime");
            var g = nba().game();
            assertTrue(g.get("venueId").isNull());
            assertTrue(g.get("startUtc").isNull());
            assertEquals(state,g.get("status").asString());
            assertTrue(VenuePages.link(g,Map.of("Knicks","url")).isEmpty());
        }
    }

    @Test void pagination() throws Exception {
        var page = JSON.readTree("{\"data\":[],\"meta\":{\"next_cursor\":42}}");
        var last = JSON.createObjectNode();
        last.putArray("data").add(row);
        last.putObject("meta");
        assertEquals(1,Schedules.nba(stub(page,last),day,day,"token",List.of()).size());
        assertThrows(IllegalArgumentException.class, () -> Schedules.nba(stub(page,page),day,day,"token",List.of()));
    }

    @Test void baseballDoubleheader() throws Exception {
        var response = JSON.readTree("""
                {"dates":[{"games":[{"gamePk":2,"season":"2026","gameNumber":2,"gameDate":"2026-12-13T02:00:00Z",
                "officialDate":"2026-12-12","status":{"abstractGameState":"Preview","detailedState":"Postponed"},
                "venue":{"id":3,"name":"Park","timeZone":{"id":"America/New_York"}},
                "teams":{"home":{"team":{"name":"A"}},"away":{"team":{"name":"B"}}}}]}]}
                """);
        var fixture = Schedules.mlb(stub(response),day,day).getFirst();
        assertEquals("postponed",fixture.game().get("status").asString());
        assertEquals(2,fixture.game().get("gameNumber").asInt());
        assertEquals("mlb-3",fixture.venue().get("id").asString());
    }

    @Test void officialDirectories() {
        StringBuilder nba = new StringBuilder(), mlb = new StringBuilder();
        for (int i=0;i<30;i++) {
            String name = i==0 ? "Sixers" : "test"+i;
            nba.append("<div class=team-links><div class=team-name>"+name+"</div><a href='http://www.nba.com/"
                    +name.toLowerCase(Locale.ROOT)+"/tickets?tracking=1'>More Options</a></div>");
            String slug = "team"+(char)('a'+i/26)+(char)('a'+i%26);
            mlb.append("<a href='/"+slug+"/tickets'>City "+slug+"</a>");
        }
        assertEquals("https://www.nba.com/sixers/tickets",VenuePages.directory("NBA",nba.toString()).get("76ers"));
        assertEquals("https://www.mlb.com/teamaa/tickets",VenuePages.directory("MLB",mlb.toString()).get("City teamaa"));
        assertThrows(IllegalArgumentException.class, () -> VenuePages.directory("NBA",
                nba.toString().replace("www.nba.com/sixers","www.nba.com.evil/sixers")));
        assertThrows(IllegalArgumentException.class, () -> VenuePages.directory("MLB","<p>Layout changed</p>"));
    }

    @Test void guideSectionsAndDrift() {
        assertArrayEquals(new String[]{"102","304"}, (String[]) VenuePages.guide("us-mia-kaseya",
                "<div class=faq_question><p>Cafe - Sections 102, 304</p></div>").getFirst().get("sections"));
        assertEquals("Location: 114",VenuePages.guide("us-dal-aac",
                "<dl><dt class=faq_list_item>Stand</dt><dd>Location: 114 Menu: drinks</dd></dl>")
                .getFirst().get("location"));
        assertThrows(IllegalArgumentException.class, () -> VenuePages.guide("us-nyc-msg","<script>FreeMSGWIFI</script>"));
        assertThrows(IllegalArgumentException.class, () -> VenuePages.guide("us-la-crypto","<p>Changed</p>"));
    }

    @Test void diningRadiusAndMissingHours() throws Exception {
        var place = JSON.readTree("{\"dba\":\"Cafe\",\"latitude\":\"40.7506\",\"longitude\":\"-73.9934\"}");
        var nyc = JSON.createArrayNode().add(place).add(place);
        nyc.addObject().put("dba","Far").put("latitude",41).put("longitude",-74);
        var items = Dining.nearby(stub(nyc),arena,day,"").get("items");
        assertEquals(1,items.size());
        assertEquals(11,items.get(0).get("straightLineMeters").asInt());
        var geo = JSON.readTree("""
                {"features":[{"properties":{"name":"Cafe","lat":40.7506,"lon":-73.9934}}]}
                """);
        assertTrue(Dining.nearby(stub(geo),arena,day,"fixture").at("/items/0/hours").isNull());
    }
}
