package backend.mcp;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import backend.adapters.LavaConnector;
import backend.gaps.GapLog;
import backend.sports.SportsStore;

/**
 * ============================================================================
 * @file: BiltApiTest
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Both travel flows against a stubbed connector, using the reply shape seen on 2026-12-12.
 *   Uses a missing sports database so the bundled examples provide destination events.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proves prices, points and events are shown correctly.
 * ============================================================================
 */
class BiltApiTest {

    private static final String REPLY = """
            {"success":true,"data":{"offers":[{"offer_id":"off_1","deeplink":"https://example.test/off_1",
            "total_price":"$112.40","total_points_required":8992,"owner":{"name":"JetBlue Airways"},
            "slices":[{"origin":"JFK","destination":"BOS","departing_at":"2027-04-15T12:50:00",
            "arriving_at":"2027-04-15T14:04:00","stops":0,"flight_numbers":["B60418"],"fare_brand":"Main"}]}],
            "results_truncated":true,"more_options_link":"[More options](https://example.test/more)"},
            "model_guidance":["private"]}""";

    private static final String AIRPORTS_BOS = """
            {"success":true,"data":{"results":[
            {"options":[{"iata":"JFK","city":"New York, NY"}]},
            {"options":[{"iata":"BOS","city":"Boston, MA"}]}]}}""";

    private final BiltConnector bilt = mock(BiltConnector.class);
    private final BiltApi api = new BiltApi(bilt, new LavaConnector(new backend.sports.SportsStore("target/missing-test.db")), new GapLog());
    /**
     * ============================================================================
     * @function: sportsUnavailable
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A SportsStore whose games() throws 503, so LavaConnector falls back to the
     *   bundled lava-sample.json events regardless of any local sports database.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps this test on fixed sample events so it gives the same result on every machine.
     * ============================================================================
     */
    private static SportsStore sportsUnavailable() {
        SportsStore store = mock(SportsStore.class);
        when(store.games(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "no sports data in tests"));
        return store;
    }
    // Sports data is unavailable here, so the connector serves the sample events
    private final SportsStore sports = mock(SportsStore.class, call -> {
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    });
    private final BiltApi api = new BiltApi(bilt, new LavaConnector(sports), new GapLog());

    /**
     * ============================================================================
     * @function: searchReturnsFlightsAndDestinationEvents
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Flow A: fields are mapped and only Boston events in the window are attached.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A flight to Boston shows the Boston event.
     * ============================================================================
     */
    @Test
    void searchReturnsFlightsAndDestinationEvents() {
        when(bilt.callTool(eq("travel_flights_airport_search"), anyMap(), anyMap())).thenReturn(AIRPORTS_BOS);
        when(bilt.callTool(eq("travel_flights_search"), anyMap(), anyMap())).thenReturn(REPLY);

        BiltApi.Trip trip = api.searchFlights(
                new BiltApi.FlightRequest("jfk", "Boston", "2027-04-15", "2027-04-18", null, null, null));

        // No cabin asked for: all four are searched, and a repeated offer is listed once
        verify(bilt, times(4)).callTool(eq("travel_flights_search"), anyMap(), anyMap());
        assertEquals(1, trip.flights().flights().size());

        BiltApi.Flight flight = trip.flights().flights().get(0);
        assertEquals("$112.40", flight.cashPrice());
        assertEquals(8992, flight.pointsRequired());
        assertEquals("B60418", flight.legs().get(0).flightNumbers().get(0));
        assertEquals("https://example.test/more", trip.flights().moreOptionsLink());
        assertEquals("sample-4", trip.events().get(0).id());
        assertEquals(1, trip.events().size());
    }

    /**
     * ============================================================================
     * @function: eventPlanSearchesAroundTheEvent
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Flow B: departs the day before, returns the day after; a home-city event is refused.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The trip is built around the event.
     * ============================================================================
     */
    @Test
    @SuppressWarnings("unchecked")
    void eventPlanSearchesAroundTheEvent() {
        when(bilt.callTool(eq("travel_flights_airport_search"), anyMap(), anyMap())).thenReturn(AIRPORTS_BOS);
        when(bilt.callTool(eq("travel_flights_search"), anyMap(), anyMap())).thenReturn(REPLY);

        api.planForEvent("sample-4", new BiltApi.PlanRequest(null, "business", null));

        ArgumentCaptor<Map<String, Object>> arguments = ArgumentCaptor.forClass(Map.class);
        verify(bilt).callTool(eq("travel_flights_search"), arguments.capture(), anyMap());
        assertEquals("2027-04-15", arguments.getValue().get("departure_date"));
        assertEquals("2027-04-17", arguments.getValue().get("return_date"));
        assertEquals("BOS", arguments.getValue().get("destination"));
        assertEquals("business", arguments.getValue().get("cabin_class"));
        when(bilt.callTool(eq("travel_flights_airport_search"), anyMap(), anyMap())).thenReturn("""
                {"success":true,"data":{"results":[
                {"options":[{"iata":"NYC","city":"New York, NY"}]},
                {"options":[{"iata":"NYC","city":"New York, NY"}]}]}}""");
        assertThrows(ResponseStatusException.class, () -> api.planForEvent("sample-1", null));
    }

    /**
     * ============================================================================
     * @function: rejectsBadInputAndBadReplies
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bad input never reaches Bilt; a failed reply is an error, not an empty list.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   No made-up or silently empty results.
     * ============================================================================
     */
    @Test
    void rejectsBadInputAndBadReplies() {
        assertThrows(ResponseStatusException.class, () -> api.searchFlights(
                new BiltApi.FlightRequest("JFK", "BOS", "2027-04-15", null, null, "luxury", null)));
        verify(bilt, never()).callTool(anyString(), anyMap(), anyMap());

        when(bilt.callTool(anyString(), anyMap(), anyMap())).thenReturn("{\"success\":false}");
        assertThrows(ResponseStatusException.class, () -> api.searchFlights(
                new BiltApi.FlightRequest("JFK", "BOS", "2027-04-15", null, null, null, null)));
    }
}
