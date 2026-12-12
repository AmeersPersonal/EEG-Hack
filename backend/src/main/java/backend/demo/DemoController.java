package backend.demo;

import java.util.Map;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.lavamock.LavaService;

/**
 * ============================================================================
 * @file: DemoController
 * @module: demo
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   HTTP API over the SIMULATED mock data. Writes require an X-Concierge header. Results keep the
 *   lava-mock envelope (status, data_notice); errors map to 4xx/5xx.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   What the demo app calls to show fans, perks, team points and exchanges.
 * ============================================================================
 */
@RestController
public class DemoController {

    private final DemoData data;

    /**
     * ============================================================================
     * @function: DemoController
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    DemoController(DemoData data) {
        this.data = data;
    }

    /**
     * ============================================================================
     * @function: LinkRequest
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body of POST /demo/links.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member consents to connect their accounts.
     * ============================================================================
     */
    record LinkRequest(String biltMemberId, String lavaFanId, String consentScope) {
    }

    /**
     * ============================================================================
     * @function: CheckinRequest
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body of POST /demo/fans/{id}/checkins.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where the fan is.
     * ============================================================================
     */
    record CheckinRequest(String venue) {
    }

    /**
     * ============================================================================
     * @function: ExchangeRequest
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body of POST /demo/exchanges.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   How many team points to convert.
     * ============================================================================
     */
    record ExchangeRequest(String biltMemberId, String lavaFanId, Long teamPoints) {
    }

    /**
     * ============================================================================
     * @function: linkedFan
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/members/{id}/fan.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Has this member connected their fan account?
     * ============================================================================
     */
    @GetMapping("/demo/members/{memberId}/fan")
    ResponseEntity<Map<String, Object>> linkedFan(@PathVariable String memberId) {
        return reply(s -> s.getLinkedFan(memberId));
    }

    /**
     * ============================================================================
     * @function: link
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /demo/links. 409 if already linked, 400 bad scope.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Connects the accounts after consent.
     * ============================================================================
     */
    @PostMapping("/demo/links")
    ResponseEntity<Map<String, Object>> link(@RequestHeader("X-Concierge") String marker,
                                             @RequestBody LinkRequest request) {
        require(request.biltMemberId(), "biltMemberId");
        require(request.lavaFanId(), "lavaFanId");
        return reply(s -> s.linkAccounts(request.biltMemberId(), request.lavaFanId(), request.consentScope()));
    }

    /**
     * ============================================================================
     * @function: profile
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/fans/{id}.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A fan profile.
     * ============================================================================
     */
    @GetMapping("/demo/fans/{fanId}")
    ResponseEntity<Map<String, Object>> profile(@PathVariable String fanId) {
        return reply(s -> s.getFanProfile(fanId));
    }

    /**
     * ============================================================================
     * @function: offers
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/teams/{team}/offers.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Team perks.
     * ============================================================================
     */
    @GetMapping("/demo/teams/{team}/offers")
    ResponseEntity<Map<String, Object>> offers(@PathVariable String team) {
        return reply(s -> s.getTeamOffers(team));
    }

    /**
     * ============================================================================
     * @function: checkin
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /demo/fans/{id}/checkins.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "I am at the game": unlocked perks and a nearby restaurant.
     * ============================================================================
     */
    @PostMapping("/demo/fans/{fanId}/checkins")
    ResponseEntity<Map<String, Object>> checkin(@RequestHeader("X-Concierge") String marker,
                                                @PathVariable String fanId, @RequestBody CheckinRequest request) {
        require(request.venue(), "venue");
        return reply(s -> s.recordCheckin(fanId, request.venue()));
    }

    /**
     * ============================================================================
     * @function: points
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/fans/{id}/points.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Team points balance and tier.
     * ============================================================================
     */
    @GetMapping("/demo/fans/{fanId}/points")
    ResponseEntity<Map<String, Object>> points(@PathVariable String fanId) {
        return reply(s -> s.teamPoints().getTeamPoints(fanId));
    }

    /**
     * ============================================================================
     * @function: catalog
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/fans/{id}/rewards.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the points can buy.
     * ============================================================================
     */
    @GetMapping("/demo/fans/{fanId}/rewards")
    ResponseEntity<Map<String, Object>> catalog(@PathVariable String fanId) {
        return reply(s -> s.teamPoints().getRewardsCatalog(fanId));
    }

    /**
     * ============================================================================
     * @function: preview
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /demo/fans/{id}/exchange-preview?teamPoints=N. Read-only.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the Bilt Points before deciding.
     * ============================================================================
     */
    @GetMapping("/demo/fans/{fanId}/exchange-preview")
    ResponseEntity<Map<String, Object>> preview(@PathVariable String fanId, @RequestParam long teamPoints) {
        return reply(s -> s.teamPoints().previewExchange(fanId, teamPoints));
    }

    /**
     * ============================================================================
     * @function: exchange
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /demo/exchanges. All or nothing; 409 when consent, limits or balance block it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns team points into Bilt Points (simulated).
     * ============================================================================
     */
    @PostMapping("/demo/exchanges")
    ResponseEntity<Map<String, Object>> exchange(@RequestHeader("X-Concierge") String marker,
                                                 @RequestBody ExchangeRequest request) {
        require(request.biltMemberId(), "biltMemberId");
        require(request.lavaFanId(), "lavaFanId");
        if (request.teamPoints() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "teamPoints is required");
        }
        return reply(s -> s.teamPoints().exchangeTeamPoints(request.biltMemberId(), request.lavaFanId(),
                request.teamPoints()));
    }

    /**
     * ============================================================================
     * @function: require
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   400 if a body field is missing or blank.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks the request.
     * ============================================================================
     */
    private static void require(String value, String name) {
        DemoData.text(value == null ? Map.of() : Map.of(name, value), name);
    }

    /**
     * ============================================================================
     * @function: reply
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Maps the result envelope to an HTTP status.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Clear success or error.
     * ============================================================================
     */
    private ResponseEntity<Map<String, Object>> reply(Function<LavaService, Map<String, Object>> operation) {
        Map<String, Object> result = data.run(operation);
        HttpStatus status = !"error".equals(result.get("status")) ? HttpStatus.OK
                : switch (String.valueOf(result.get("reason"))) {
                    case "member_not_found", "fan_not_found" -> HttpStatus.NOT_FOUND;
                    case "invalid_scope", "invalid_amount", "missing_argument" -> HttpStatus.BAD_REQUEST;
                    case "exchange_failed" -> HttpStatus.INTERNAL_SERVER_ERROR;
                    default -> HttpStatus.CONFLICT;
                };
        return ResponseEntity.status(status).body(result);
    }
}
