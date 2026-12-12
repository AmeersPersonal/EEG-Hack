package backend.mcp;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import backend.adapters.LavaConnector;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: BiltApi
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   The two LAVA/Bilt travel flows of bilt_api.md over HTTP. Flights come from the Member MCP tool
 *   travel_flights_search through BiltConnector (member sign-in, rate limit, permission check), not
 *   from an unauthenticated web endpoint. Events are LAVA sample data. Searches only: books nothing.
 *   POST, so LocalOnlyFilter refuses other websites.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Pick a flight and see what is on where you land, or pick an event and get the flights to it,
 *   with real cash and Bilt Point prices.
 * ============================================================================
 */
@RestController
public class BiltApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SEARCH_TOOL = "travel_flights_search";
    private static final String AIRPORT_TOOL = "travel_flights_airport_search";
    /** The New York metro code: all its airports. */
    private static final String DEFAULT_HOME = "NYC";
    /** Searched when no cabin is asked for. Bilt's economy results include basic economy. */
    private static final List<String> ALL_CABINS = List.of("economy", "premium_economy", "business", "first");
    private static final Set<String> CABINS =
            Set.of("economy", "premium_economy", "business", "first", "basic_economy");
    /** Places Bilt's airport lookup returns nothing for. */
    private static final Map<String, String> CITY_ALIASES = Map.of("brooklyn", "New York");

    /** Only the cities in the LAVA sample data; the feed carries no airport codes. */
    private static final Map<String, String> CITY_AIRPORTS = Map.of(
            "New York", "JFK", "Brooklyn", "JFK", "Boston", "BOS");
    private static final Map<String, List<String>> AIRPORT_CITIES = Map.of(
            "JFK", List.of("New York", "Brooklyn"), "LGA", List.of("New York", "Brooklyn"),
            "EWR", List.of("New York", "Brooklyn"), "BOS", List.of("Boston"));

    /**
     * ============================================================================
     * @function: FlightRequest
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   origin and destination are a city, airport name or upper-case IATA/metro code; dates are
     *   YYYY-MM-DD. Optional: returnDate, adults (default 1), cabinClass (default: every cabin),
     *   offset (next page of 20 per cabin).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where and when the member wants to fly.
     * ============================================================================
     */
    public record FlightRequest(String origin, String destination, String departureDate, String returnDate,
                                Integer adults, String cabinClass, Integer offset) {
    }

    /**
     * ============================================================================
     * @function: PlanRequest
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Optional home city or code (default NYC), cabinClass (default: every cabin) and offset.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where the member flies from.
     * ============================================================================
     */
    public record PlanRequest(String homeAirport, String cabinClass, Integer offset) {
    }

    /**
     * ============================================================================
     * @function: Leg
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One slice of an offer; times are airport-local, without an offset.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One direction of a trip.
     * ============================================================================
     */
    public record Leg(String origin, String destination, String departingAt, String arrivingAt,
                      List<String> flightNumbers, int stops) {
    }

    /**
     * ============================================================================
     * @function: Flight
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One offer. cashPrice is Bilt's formatted string; pointsRequired is Bilt's own figure.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A flight with its price in dollars and in points, and a link to book it on Bilt.
     * ============================================================================
     */
    public record Flight(String offerId, String airline, String cabin, String fare, String cashPrice, long pointsRequired,
                         String bookingLink, List<Leg> legs) {
    }

    /**
     * ============================================================================
     * @function: FlightResults
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One page of offers per cabin; truncated means Bilt has more (offset, or moreOptionsLink).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The flights found.
     * ============================================================================
     */
    public record FlightResults(List<Flight> flights, boolean truncated, String moreOptionsLink) {
    }

    /**
     * ============================================================================
     * @function: Trip
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Flights plus LAVA events; for a flight search, the events at the destination in the window.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The trip card: how to get there and what is on.
     * ============================================================================
     */
    public record Trip(FlightResults flights, List<LavaConnector.Event> events) {
    }

    /**
     * ============================================================================
     * @function: Place
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A resolved airport or metro code and its city name (empty if the lookup gave none).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where a flight starts or ends.
     * ============================================================================
     */
    private record Place(String code, String city) {
    }

    private final BiltConnector bilt;
    private final LavaConnector lava;
    private final GapLog gaps;

    /**
     * ============================================================================
     * @function: BiltApi
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public BiltApi(BiltConnector bilt, LavaConnector lava, GapLog gaps) {
        this.bilt = bilt;
        this.lava = lava;
        this.gaps = gaps;
    }

    /**
     * ============================================================================
     * @function: searchFlights
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /travel/flights (flow A). Events match the destination city between departureDate and
     *   returnDate (departureDate and the 3 days after when one way). 400 bad input, 401 signed out,
     *   429 rate limited, 502 Bilt failure.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds flights and shows what is on while the member is there.
     * ============================================================================
     */
    @PostMapping("/travel/flights")
    public Trip searchFlights(@RequestBody FlightRequest request) {
        String from = place(request.origin());
        String to = place(request.destination());
        LocalDate departure = date(request.departureDate());
        LocalDate back = request.returnDate() == null ? null : date(request.returnDate());
        int adults = request.adults() == null ? 1 : request.adults();
        if (back != null && back.isBefore(departure)) {
            throw badRequest("returnDate is before departureDate");
        }
        if (adults < 1 || adults > 9) {
            throw badRequest("adults must be 1-9");
        }
        List<String> cabins = cabins(request.cabinClass());
        int offset = offset(request.offset());
        List<Place> places = resolve(List.of(from, to));
        Place destination = places.get(1);
        FlightResults flights = search(places.get(0).code(), destination.code(), departure, back, adults,
                cabins, offset);

        LocalDate end = back == null ? departure.plusDays(3) : back;
        List<LavaConnector.Event> events = lava.events().stream()
                .filter(e -> city(e.city()).equalsIgnoreCase(destination.city()))
                .filter(e -> {
                    LocalDate day = LocalDate.parse(e.date());
                    return !day.isBefore(departure) && !day.isAfter(end);
                })
                .toList();
        gaps.record("travel.no-affinity-profile", "adapters",
                "No LAVA profile of interests or check-ins: destination events are not ranked for the member.");
        return new Trip(flights, events);
    }

    /**
     * ============================================================================
     * @function: planForEvent
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /travel/events/{eventId}/plan (flow B). Round trip from the day before the event to the
     *   day after. 404 unknown event, 422 unknown place or an event in the home city. Booking is
     *   the offer's Bilt link; no checkout session is created.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns an event ticket into a ready-to-book trip.
     * ============================================================================
     */
    @PostMapping("/travel/events/{eventId}/plan")
    public Trip planForEvent(@PathVariable String eventId, @RequestBody(required = false) PlanRequest request) {
        LavaConnector.Event event = lava.events().stream().filter(e -> e.id().equals(eventId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown event: " + eventId));
        String from = request == null || request.homeAirport() == null
                ? DEFAULT_HOME : place(request.homeAirport());
        List<String> cabins = cabins(request == null ? null : request.cabinClass());
        int offset = offset(request == null ? null : request.offset());
        List<Place> places = resolve(List.of(from, city(event.city())));
        Place home = places.get(0);
        Place destination = places.get(1);
        if (home.city().equalsIgnoreCase(city(event.city()))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "The event is in the home city.");
        }
        LocalDate day = LocalDate.parse(event.date());
        FlightResults flights = search(home.code(), destination.code(), day.minusDays(1), day.plusDays(1), 1,
                cabins, offset);
        gaps.record("travel.no-flight-checkout", "checkout",
                "Bilt Checkout cannot sell a flight from a partner cart; booking is a link to Bilt Travel.");
        return new Trip(flights, List.of(event));
    }

    /**
     * ============================================================================
     * @function: search
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Calls travel_flights_search once per cabin and merges by offer id, keeping only the fields
     *   above; the rest of each reply (Bilt's model_guidance included) is dropped. No limit on
     *   airlines or stops. Every cabin must succeed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks Bilt for live flights in every class asked for.
     * ============================================================================
     */
    private FlightResults search(String origin, String destination, LocalDate departure, LocalDate back,
                                 int adults, List<String> cabins, int offset) {
        Map<String, Flight> flights = new LinkedHashMap<>();
        boolean truncated = false;
        String more = "";
        Map<String, String> turnCache = new HashMap<>();
        for (String cabin : cabins) {
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("origin", origin);
            arguments.put("destination", destination);
            arguments.put("departure_date", departure.toString());
            if (back != null) {
                arguments.put("return_date", back.toString());
            }
            arguments.put("adults", adults);
            arguments.put("cabin_class", cabin);
            if (offset > 0) {
                arguments.put("offset", offset);
            }

            JsonNode data = call(SEARCH_TOOL, arguments, turnCache);
            if (!data.path("offers").isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt flight search failed.");
            }
            for (JsonNode offer : data.path("offers")) {
                Flight flight = flight(offer, cabin);
                flights.putIfAbsent(flight.offerId(), flight);
            }
            truncated |= data.path("results_truncated").asBoolean(false);
            if (more.isEmpty()) {
                // The link arrives as Markdown: [More options](url)
                more = data.path("more_options_link").asString("")
                        .replaceAll("^\\[[^\\]]*]\\((.*)\\)$", "$1");
            }
        }
        return new FlightResults(List.copyOf(flights.values()), truncated, more);
    }

    /**
     * ============================================================================
     * @function: flight
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Maps one offer; cabin falls back to the one searched.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads one flight.
     * ============================================================================
     */
    private static Flight flight(JsonNode offer, String searchedCabin) {
        List<Leg> legs = new ArrayList<>();
        for (JsonNode slice : offer.path("slices")) {
            List<String> numbers = new ArrayList<>();
            slice.path("flight_numbers").forEach(n -> numbers.add(n.asString("")));
            legs.add(new Leg(slice.path("origin").asString(""), slice.path("destination").asString(""),
                    slice.path("departing_at").asString(""), slice.path("arriving_at").asString(""),
                    numbers, slice.path("stops").asInt(0)));
        }
        JsonNode first = offer.path("slices").path(0);
        return new Flight(offer.path("offer_id").asString(""), offer.path("owner").path("name").asString(""),
                first.path("seat_info").path(0).path("cabin_class").asString(searchedCabin),
                first.path("fare_brand").asString(""), offer.path("total_price").asString(""),
                offer.path("total_points_required").asLong(0), offer.path("deeplink").asString(""), legs);
    }

    /**
     * ============================================================================
     * @function: call
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One tool call through BiltConnector; returns "data", or 502 unless success=true.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One question to Bilt.
     * ============================================================================
     */
    private JsonNode call(String tool, Map<String, Object> arguments, Map<String, String> turnCache) {
        JsonNode reply;
        try {
            reply = JSON.readTree(bilt.callTool(tool, arguments, turnCache));
        } catch (JacksonException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt sent an unreadable reply.", e);
        }
        if (!reply.path("success").asBoolean(false)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt travel lookup failed.");
        }
        return reply.path("data");
    }

    /**
     * ============================================================================
     * @function: resolve
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One travel_flights_airport_search call for all places. A code keeps itself; a name takes
     *   Bilt's first match, 422 if there is none.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns any city or airport into somewhere to fly.
     * ============================================================================
     */
    private List<Place> resolve(List<String> queries) {
        JsonNode results = call(AIRPORT_TOOL, Map.of("queries", queries), new HashMap<>()).path("results");
        List<Place> places = new ArrayList<>();
        for (int i = 0; i < queries.size(); i++) {
            String query = queries.get(i);
            boolean code = query.matches("[A-Z]{3}");
            JsonNode options = results.path(i).path("options");
            JsonNode match = code ? null : options.path(0);
            for (JsonNode option : options) {
                if (code && query.equals(option.path("iata").asString(""))) {
                    match = option;
                }
            }
            String iata = code ? query : match.path("iata").asString("");
            if (iata.isEmpty()) {
                gaps.record("travel.unknown-place", "mcp", "Bilt's airport lookup did not know a place.");
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "No airport found for " + query);
            }
            places.add(new Place(iata, match == null ? "" : city(match.path("city").asString(""))));
        }
        return places;
    }

    /**
     * ============================================================================
     * @function: city
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Drops the region ("Boston, MA" to "Boston") and applies aliases.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Matches city names.
     * ============================================================================
     */
    private static String city(String name) {
        String city = name.split(",")[0].strip();
        return CITY_ALIASES.getOrDefault(city.toLowerCase(Locale.ROOT), city);
    }

    /**
     * ============================================================================
     * @function: place
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A non-blank place of at most 80 characters, aliases applied; otherwise 400.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks a place was given.
     * ============================================================================
     */
    private static String place(String value) {
        if (value == null || value.isBlank() || value.length() > 80) {
            throw badRequest("origin and destination must be a city or airport");
        }
        String place = value.strip();
        return CITY_ALIASES.getOrDefault(place.toLowerCase(Locale.ROOT), place);
    }

    /**
     * ============================================================================
     * @function: cabins
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The one cabin asked for, or all four when none is; 400 for an unknown one.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Which classes to show.
     * ============================================================================
     */
    private static List<String> cabins(String cabinClass) {
        if (cabinClass == null) {
            return ALL_CABINS;
        }
        if (!CABINS.contains(cabinClass)) {
            throw badRequest("cabinClass must be one of " + CABINS);
        }
        return List.of(cabinClass);
    }

    /**
     * ============================================================================
     * @function: offset
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Paging offset, default 0; 400 if negative.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks for more results.
     * ============================================================================
     */
    private static int offset(Integer offset) {
        if (offset != null && offset < 0) {
            throw badRequest("offset must not be negative");
        }
        return offset == null ? 0 : offset;
    }

    /**
     * ============================================================================
     * @function: date
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Parses YYYY-MM-DD; otherwise 400. Bilt enforces the booking window.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks the date.
     * ============================================================================
     */
    private static LocalDate date(String value) {
        try {
            return LocalDate.parse(value == null ? "" : value);
        } catch (DateTimeParseException e) {
            throw badRequest("dates must be YYYY-MM-DD");
        }
    }

    /**
     * ============================================================================
     * @function: badRequest
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 400 with the reason.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says what to fix.
     * ============================================================================
     */
    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
