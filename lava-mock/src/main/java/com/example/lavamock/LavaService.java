/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import com.example.lavamock.sports.LavaPrices;
import com.example.lavamock.sports.NearbyDining;
import com.example.lavamock.sports.SportsCatalog;
import com.example.lavamock.sports.SportsPaths;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: LavaService
 * @module: lava-mock
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   The five core mock LAVA operations (team points live in {@link TeamPointsService}). Each returns
 *   a JSON-friendly map with a {@code status} field: "ok", "linked", "not_linked" or "error" (with a
 *   {@code reason}).
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The simulated fan-loyalty rules: profiles, perks, account linking and check-ins.
 * ============================================================================
 */
public class LavaService {

    public static final Set<String> CONSENT_SCOPES = Set.of("profile_only", "profile_and_checkins", "full");
    private static final Set<String> SCOPES_ALLOWING_CHECKINS = Set.of("profile_and_checkins", "full");
    private static final List<String> MOCK_GATES = List.of("Gate A", "Gate B", "Gate C", "Gate D");
    private static final int MAX_VENUE_LENGTH = 200;
    private static final String NOTICE = "SIMULATED data for a hackathon prototype. Not real Bilt or LAVA data.";

    private final SportsCatalog sports;
    private final IdentityStore identity;
    private final FanDocumentStore fans;
    private final TeamPointsService teamPoints;
    private final PartnerEarningsService partnerEarnings;

    public LavaService(IdentityStore identity, FanDocumentStore fans, JsonMapper mapper) {
        this(identity, fans, mapper, new SportsCatalog(SportsPaths.database(System.getenv("SPORTS_DB_PATH"))));
    }

    LavaService(IdentityStore identity, FanDocumentStore fans, JsonMapper mapper, SportsCatalog sports) {
        this.sports = sports;
        this.identity = identity;
        this.fans = fans;
        this.teamPoints = new TeamPointsService(identity, fans, mapper);
        this.partnerEarnings = new PartnerEarningsService(identity, fans);
    }

    /**
     * Builds the stores from resolved paths. Missing runtime files are created from the seeds:
     * the SQLite DB from the .sql file, the working JSON from lava_fans.json.
     */
    public static LavaService open(DataPaths paths, JsonMapper mapper) {
        return new LavaService(
                new IdentityStore(paths.database(), paths.sqlScript()),
                new FanDocumentStore(paths.fanDocuments(), paths.fanSeed(), mapper),
                mapper);
    }

    public IdentityStore identityStore() {
        return identity;
    }

    /** Team loyalty points, spent only on team rewards. */
    public TeamPointsService teamPoints() {
        return teamPoints;
    }

    /** Points for paying at a dining partner, in the one program the fan picked. */
    public PartnerEarningsService partnerEarnings() {
        return partnerEarnings;
    }

    // ------------------------------------------------------------------ get_fan_profile

    public Map<String, Object> getFanProfile(String lavaFanId) {
        Optional<Map<String, Object>> doc = fans.find(lavaFanId);
        if (doc.isEmpty()) {
            return error("fan_not_found", "No LAVA fan document for " + lavaFanId);
        }
        Map<String, Object> out = ok();
        out.put("lava_fan_id", lavaFanId);
        identity.findFan(lavaFanId).ifPresent(row -> {
            out.put("team", row.get("team"));
            out.put("league", row.get("league"));
            out.put("pass_id", row.get("pass_id"));
        });
        // Public schedules are team context. Never write them to a fan's personal tickets.
        if (out.get("team") instanceof String team && out.get("league") instanceof String league) {
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            try {
                var schedule = sports.games(today.minusDays(1), today.plusDays(30), league, team);
                out.put("public_schedule", schedule);
                out.put("data_notice", "SIMULATED fan, passes, points and document. public_schedule contains "
                        + "imported public games. No attendance, ownership or seat availability is implied.");
            } catch (SportsCatalog.Unavailable offline) {
                // The original simulation still works before the first import.
            }
        }
        out.put("document", doc.get());
        out.put("simulated_prices", profilePrices(doc.get()));
        return out;
    }

    // ------------------------------------------------------------------ find_games

    /**
     * Upcoming scheduled games (today to +30 days) from the sports catalog, for planning a trip.
     * league: NBA, MLB, NFL, NHL, MLS or "any". where: a 2-letter state code (exact), or text matched
     * against city, venue and team names, or "any". At most 20 games, soonest first, each with its
     * venue address, SIMULATED ticketPrice and a SIMULATED lounge_pass price. Read-only.
     */
    public Map<String, Object> findGames(String league, String where) {
        String lg = league == null || league.isBlank() || league.trim().equalsIgnoreCase("any")
                ? null : league.trim().toUpperCase(java.util.Locale.ROOT);
        String w = where == null ? "" : where.trim().toLowerCase(java.util.Locale.ROOT);
        boolean any = w.isEmpty() || w.equals("any");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<Map<String, Object>> games;
        try {
            games = sports.games(today, today.plusDays(30), lg, null);
        } catch (SportsCatalog.Unavailable offline) {
            return error("sports_unavailable", "No sports catalog yet. Run the sports import (task demo).");
        }
        Instant now = Instant.now();
        List<Map<String, Object>> found = new ArrayList<>();
        for (Map<String, Object> g : games) {
            if (!"scheduled".equals(g.get("status"))
                    || (g.get("startUtc") instanceof String t && Instant.parse(t).isBefore(now))) {
                continue;
            }
            if (!any) {
                boolean match = w.length() == 2
                        ? w.equalsIgnoreCase(String.valueOf(g.get("state")))
                        : java.util.stream.Stream.of("state", "city", "home", "away", "venueName")
                            .anyMatch(k -> g.get(k) instanceof String v && v.toLowerCase(java.util.Locale.ROOT).contains(w));
                if (!match) {
                    continue;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (String k : List.of("id", "league", "date", "startLocal", "away", "home", "venueName", "venueAddress",
                    "city", "state", "teamTicketUrl", "ticketPrice", "nearbyDining", "sample", "simulated", "source")) {
                if (g.get(k) != null) {
                    row.put(k, g.get(k));
                }
            }
            if (g.get("venueName") instanceof String venueName) {
                row.put("lounge_pass", LavaPrices.label(LavaPrices.itemCents(
                        "lounge_pass:" + venueName.toLowerCase(java.util.Locale.ROOT), venueName + " lounge pass"),
                        "simulated", null));
            }
            found.add(row);
            if (found.size() >= 20) {
                break;
            }
        }
        Map<String, Object> out = ok();
        out.put("league", lg == null ? "any" : lg);
        out.put("where", any ? "any" : where.trim());
        out.put("games", found);
        out.put("data_notice", "Games with sample/simulated true are SIMULATED demo games; others are imported "
                + "public schedules. ticketPrice is a SIMULATED LAVA price in USD, never a Bilt price. No seat "
                + "availability or ticket ownership is implied. 'city' is the nearest metro for flights and hotels. "
                + NearbyDining.NOTICE);
        return out;
    }

    // ------------------------------------------------------------------ SIMULATED prices

    /**
     * SIMULATED prices for the fan document's mock games and offers, keyed by game_id and
     * offer_id. The stored document is never changed. Not Bilt prices; never converted to points.
     */
    static Map<String, Object> profilePrices(Map<String, Object> doc) {
        Map<String, Object> games = new LinkedHashMap<>();
        List<Object> upcoming = FanDocumentStore.asList(doc.get("upcoming_games"));
        for (Object g : upcoming == null ? List.of() : upcoming) {
            Map<String, Object> game = FanDocumentStore.asMap(g);
            if (game != null && game.get("game_id") != null) {
                games.put(String.valueOf(game.get("game_id")), mockTicketPrice(game));
            }
        }
        Map<String, Object> offers = new LinkedHashMap<>();
        List<Object> list = FanDocumentStore.asList(doc.get("offers"));
        for (Object o : list == null ? List.of() : list) {
            Map<String, Object> offer = FanDocumentStore.asMap(o);
            if (offer != null && offer.get("offer_id") != null) {
                offers.put(String.valueOf(offer.get("offer_id")), perkPrice(offer));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tickets_by_game_id", games);
        out.put("perks_by_offer_id", offers);
        out.put("notice", LavaPrices.NOTICE);
        return out;
    }

    /** SIMULATED ticket price for a fan document's mock game (the four demo teams are NBA). */
    static Map<String, Object> mockTicketPrice(Map<String, Object> game) {
        LocalDate day = null;
        try {
            day = Instant.parse(String.valueOf(game.get("date"))).atZone(ZoneOffset.UTC).toLocalDate();
        } catch (java.time.format.DateTimeParseException noDate) {
            // Price without the weekday and lead-time factors.
        }
        String venue = String.valueOf(game.get("venue")).toLowerCase(java.util.Locale.ROOT);
        String venueId = venue.contains("garden") ? "us-nyc-msg" : venue.contains("kaseya") ? "us-mia-kaseya"
                : venue.contains("crypto") ? "us-la-crypto" : venue.contains("american airlines") ? "us-dal-aac" : venue;
        return LavaPrices.label(LavaPrices.ticketCents(String.valueOf(game.get("game_id")), "NBA", venueId, day,
                LocalDate.now(ZoneOffset.UTC)), "simulated", null);
    }

    /** SIMULATED price (list value) of a team perk. */
    static Map<String, Object> perkPrice(Map<String, Object> offer) {
        return LavaPrices.label(LavaPrices.itemCents(String.valueOf(offer.get("offer_id")),
                String.valueOf(offer.get("title"))), "simulated", null);
    }

    /** Copies of the offers with a SIMULATED "price" added; the originals stay untouched. */
    private static List<Map<String, Object>> pricedOffers(List<Map<String, Object>> offers) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> offer : offers) {
            Map<String, Object> copy = new LinkedHashMap<>(offer);
            copy.put("price", perkPrice(offer));
            out.add(copy);
        }
        return out;
    }

    // ------------------------------------------------------------------ get_team_offers

    public Map<String, Object> getTeamOffers(String team) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        String matchedTeam = null;
        for (Map<String, Object> doc : fans.findAll()) {
            Object docTeam = doc.get("team");
            if (docTeam instanceof String t && team != null && t.equalsIgnoreCase(team.trim())) {
                matchedTeam = t;
                List<Object> offers = FanDocumentStore.asList(doc.get("offers"));
                if (offers != null) {
                    for (Object o : offers) {
                        Map<String, Object> offer = FanDocumentStore.asMap(o);
                        if (offer != null) {
                            byId.putIfAbsent(String.valueOf(offer.get("offer_id")), offer);
                        }
                    }
                }
            }
        }
        Map<String, Object> out = ok();
        out.put("team", matchedTeam != null ? matchedTeam : team);
        out.put("offers", pricedOffers(new ArrayList<>(byId.values())));
        if (matchedTeam == null) {
            out.put("note", "No mock offers for this team. Known teams: " + knownTeams());
        }
        return out;
    }

    // ------------------------------------------------------------------ get_linked_fan

    public Map<String, Object> getLinkedFan(String biltMemberId) {
        if (identity.findMember(biltMemberId).isEmpty()) {
            return error("member_not_found", "No Bilt member " + biltMemberId);
        }
        Optional<Map<String, Object>> link = identity.findLinkByMember(biltMemberId);
        if (link.isEmpty()) {
            Map<String, Object> out = status("not_linked");
            out.put("bilt_member_id", biltMemberId);
            out.put("hint", "Ask the member for consent, then call link_accounts.");
            return out;
        }
        Map<String, Object> out = status("linked");
        out.putAll(link.get());
        return out;
    }

    // ------------------------------------------------------------------ link_accounts

    public Map<String, Object> linkAccounts(String biltMemberId, String lavaFanId, String consentScope) {
        if (consentScope == null || !CONSENT_SCOPES.contains(consentScope)) {
            return error("invalid_scope", "consent_scope must be one of " + CONSENT_SCOPES);
        }
        if (identity.findMember(biltMemberId).isEmpty()) {
            return error("member_not_found", "No Bilt member " + biltMemberId);
        }
        if (identity.findFan(lavaFanId).isEmpty()) {
            return error("fan_not_found", "No LAVA fan " + lavaFanId);
        }
        Optional<Map<String, Object>> existing = identity.findLinkByMember(biltMemberId);
        if (existing.isPresent()) {
            Map<String, Object> out = error("already_linked",
                    biltMemberId + " is already linked to " + existing.get().get("lava_fan_id"));
            out.put("existing_link", existing.get());
            return out;
        }
        Optional<Map<String, Object>> fanLink = identity.findLinkByFan(lavaFanId);
        if (fanLink.isPresent()) {
            return error("already_linked", lavaFanId + " is already linked to another Bilt member");
        }

        String consentedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        try {
            identity.insertLink(biltMemberId, lavaFanId, consentScope, consentedAt);
        } catch (SQLException e) {
            // Backstop: UNIQUE / FOREIGN KEY / CHECK constraints in SQLite still guard the data.
            return error("constraint_violation", e.getMessage());
        }
        Map<String, Object> out = status("linked");
        out.putAll(identity.findLinkByMember(biltMemberId).orElseThrow());
        return out;
    }

    // ------------------------------------------------------------------ record_checkin

    /**
     * ============================================================================
     * @function: recordCheckin
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Trims the venue, then rejects blank ({@code missing_argument}) or over
     *   {@value #MAX_VENUE_LENGTH} characters ({@code invalid_venue}) before anything is written.
     *   Otherwise appends the check-in to the working JSON and returns offers, dining partner and
     *   consent-gated Bilt rewards. Unknown fan returns {@code fan_not_found}.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "I am at the game": saves the visit and shows what it unlocks. Oversized venue text is
     *   refused and never stored.
     * ============================================================================
     */
    public Map<String, Object> recordCheckin(String lavaFanId, String venue) {
        if (venue == null || venue.isBlank()) {
            return error("missing_argument", "venue is required");
        }
        String venueName = venue.trim();
        if (venueName.length() > MAX_VENUE_LENGTH) {
            return error("invalid_venue", "venue must be at most " + MAX_VENUE_LENGTH + " characters");
        }
        Map<String, Object> checkin = new LinkedHashMap<>();
        Optional<Map<String, Object>> updated = fans.update(lavaFanId, doc -> {
            List<Object> checkins = FanDocumentStore.asList(doc.get("checkins"));
            if (checkins == null) {
                checkins = new ArrayList<>();
                doc.put("checkins", checkins);
            }
            checkin.put("date", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            checkin.put("venue", venueName);
            checkin.put("gate", MOCK_GATES.get(checkins.size() % MOCK_GATES.size()));
            checkin.put("spend_usd", 0.0);
            checkin.put("source", "record_checkin (simulated)");
            checkins.add(checkin);
        });
        if (updated.isEmpty()) {
            return error("fan_not_found", "No LAVA fan document for " + lavaFanId);
        }
        Map<String, Object> doc = updated.get();

        Map<String, Object> out = ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("team", doc.get("team"));
        out.put("tier", tierLabel(doc));
        out.put("checkin", checkin);
        out.put("total_checkins", FanDocumentStore.asList(doc.get("checkins")).size());
        out.put("qualifying_offers", qualifyingOffers(doc));
        out.put("dining_partner", findDiningPartner(venueName, doc));
        Map<String, Object> biltRewards = biltRewards(lavaFanId);
        out.put("bilt_rewards", biltRewards);
        if (!"none".equals(((Map<?, ?>) out.get("dining_partner")).get("matched_by"))) {
            out.put("points_choice", pointsChoice(Boolean.TRUE.equals(biltRewards.get("eligible"))));
        }
        return out;
    }

    // ------------------------------------------------------------------ game-day context (read-only)

    /**
     * ============================================================================
     * @function: gameDayContext
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Read-only: what a check-in at this venue would show (tier, qualifying offers, dining
     *   partner, bilt_rewards, points_choice), plus earn_options (PartnerEarningsService.check per
     *   allowed program, with a ready earn tag for checkout) and next_home_game (the soonest home
     *   game at the venue after {@code now}, else null). Writes nothing. Errors: missing_argument,
     *   invalid_venue, fan_not_found.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "Plan my game day": perks, a nearby restaurant and what eating there earns, before the
     *   fan has checked in.
     * ============================================================================
     */
    public Map<String, Object> gameDayContext(String lavaFanId, String venue, Instant now) {
        if (venue == null || venue.isBlank()) {
            return error("missing_argument", "venue is required");
        }
        String venueName = venue.trim();
        if (venueName.length() > MAX_VENUE_LENGTH) {
            return error("invalid_venue", "venue must be at most " + MAX_VENUE_LENGTH + " characters");
        }
        Optional<Map<String, Object>> found = fans.find(lavaFanId);
        if (found.isEmpty()) {
            return error("fan_not_found", "No LAVA fan document for " + lavaFanId);
        }
        Map<String, Object> doc = found.get();
        Map<String, Object> partner = findDiningPartner(venueName, doc);

        Map<String, Object> out = ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("team", doc.get("team"));
        out.put("tier", tierLabel(doc));
        out.put("venue", venueName);
        Map<String, Object> next = nextHomeGame(doc, venueName, now);
        if (next != null) {
            next = new LinkedHashMap<>(next);
            next.put("ticketPrice", mockTicketPrice(next));
        }
        out.put("next_home_game", next);
        out.put("qualifying_offers", pricedOffers(qualifyingOffers(doc)));
        out.put("lounge_pass", LavaPrices.label(LavaPrices.itemCents("lounge_pass:" + venueName.toLowerCase(java.util.Locale.ROOT),
                venueName + " lounge pass"), "simulated", null));
        out.put("dining_partner", partner);
        Map<String, Object> biltRewards = biltRewards(lavaFanId);
        out.put("bilt_rewards", biltRewards);
        List<Map<String, Object>> earnOptions = new ArrayList<>();
        if (!"none".equals(partner.get("matched_by"))) {
            Map<String, Object> choice = pointsChoice(Boolean.TRUE.equals(biltRewards.get("eligible")));
            out.put("points_choice", choice);
            for (Object program : (List<?>) choice.get("options")) {
                Map<String, Object> check = partnerEarnings.check(lavaFanId, (String) partner.get("partner_id"),
                        (String) program);
                if ("ok".equals(check.get("status"))) {
                    Map<String, Object> option = new LinkedHashMap<>();
                    option.put("program", program);
                    option.put("currency", check.get("currency"));
                    option.put("points_per_dollar", check.get("points_per_dollar"));
                    option.put("earn", Map.of("lavaFanId", lavaFanId, "diningPartnerId", partner.get("partner_id"),
                            "program", program));
                    earnOptions.add(option);
                }
            }
        }
        out.put("earn_options", earnOptions);
        out.put("read_only", true);
        return out;
    }

    /** The soonest home game at {@code venue} (case-insensitive) dated after {@code now}, or null. */
    private static Map<String, Object> nextHomeGame(Map<String, Object> doc, String venue, Instant now) {
        Map<String, Object> next = null;
        Instant nextAt = null;
        List<Object> games = FanDocumentStore.asList(doc.get("upcoming_games"));
        for (Object g : games == null ? List.of() : games) {
            Map<String, Object> game = FanDocumentStore.asMap(g);
            if (game == null || !Boolean.TRUE.equals(game.get("home")) || !(game.get("venue") instanceof String v)
                    || !v.equalsIgnoreCase(venue) || !(game.get("date") instanceof String date)) {
                continue;
            }
            Instant at;
            try {
                at = Instant.parse(date);
            } catch (java.time.format.DateTimeParseException e) {
                continue;
            }
            if (at.isAfter(now) && (nextAt == null || at.isBefore(nextAt))) {
                next = game;
                nextAt = at;
            }
        }
        return next;
    }

    private static String tierLabel(Map<String, Object> doc) {
        Map<String, Object> profile = FanDocumentStore.asMap(doc.get("fan_profile"));
        return profile == null ? null : (String) profile.get("tier");
    }

    /** Offers whose min_tier the fan's tier reaches. */
    private static List<Map<String, Object>> qualifyingOffers(Map<String, Object> doc) {
        Optional<Tier> tier = Tier.fromLabel(tierLabel(doc));
        List<Map<String, Object>> qualifying = new ArrayList<>();
        List<Object> offers = FanDocumentStore.asList(doc.get("offers"));
        if (offers != null && tier.isPresent()) {
            for (Object o : offers) {
                Map<String, Object> offer = FanDocumentStore.asMap(o);
                if (offer == null) {
                    continue;
                }
                Optional<Tier> required = Tier.fromLabel((String) offer.get("min_tier"));
                if (required.isPresent() && tier.get().qualifiesFor(required.get())) {
                    qualifying.add(offer);
                }
            }
        }
        return qualifying;
    }

    /** Which programs' points the fan may pick at the dining partner. Picking one never moves points. */
    private static Map<String, Object> pointsChoice(boolean biltEligible) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("options", biltEligible ? List.of("BILT", "LAVA") : List.of("LAVA"));
        out.put("note", "Use one program's points per purchase. Points are never moved between programs.");
        return out;
    }

    /** Dining partner by the check-in venue, else by the fan's home venue from upcoming games. */
    private Map<String, Object> findDiningPartner(String venue, Map<String, Object> doc) {
        Optional<Map<String, Object>> partner = identity.findDiningPartnerByVenue(venue);
        String matchedBy = "checkin_venue";
        if (partner.isEmpty()) {
            String home = homeVenue(doc);
            if (home != null) {
                partner = identity.findDiningPartnerByVenue(home);
                matchedBy = "fan_home_venue";
            }
        }
        if (partner.isEmpty()) {
            Map<String, Object> none = new LinkedHashMap<>();
            none.put("matched_by", "none");
            none.put("note", "No mock dining partner near " + venue);
            return none;
        }
        Map<String, Object> out = new LinkedHashMap<>(partner.get());
        out.put("matched_by", matchedBy);
        return out;
    }

    private static String homeVenue(Map<String, Object> doc) {
        List<Object> games = FanDocumentStore.asList(doc.get("upcoming_games"));
        if (games != null) {
            for (Object g : games) {
                Map<String, Object> game = FanDocumentStore.asMap(g);
                if (game != null && Boolean.TRUE.equals(game.get("home")) && game.get("venue") instanceof String v) {
                    return v;
                }
            }
        }
        return null;
    }

    /** Bilt-side perks only flow if the member consented to share check-ins. */
    private Map<String, Object> biltRewards(String lavaFanId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Optional<Map<String, Object>> link = identity.findLinkByFan(lavaFanId);
        if (link.isEmpty()) {
            out.put("eligible", false);
            out.put("reason", "not_linked");
            return out;
        }
        String scope = (String) link.get().get("consent_scope");
        if (!SCOPES_ALLOWING_CHECKINS.contains(scope)) {
            out.put("eligible", false);
            out.put("reason", "consent_scope_excludes_checkins");
            out.put("consent_scope", scope);
            return out;
        }
        out.put("eligible", true);
        out.put("bilt_member_id", link.get().get("bilt_member_id"));
        out.put("bilt_status", link.get().get("bilt_status"));
        out.put("points_balance", link.get().get("points_balance"));
        out.put("consent_scope", scope);
        out.put("note", "Dining partner multiplier applies if the member chooses Bilt points (simulated).");
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private List<String> knownTeams() {
        Set<String> teams = new LinkedHashSet<>();
        for (Map<String, Object> doc : fans.findAll()) {
            if (doc.get("team") instanceof String t) {
                teams.add(t);
            }
        }
        return new ArrayList<>(teams);
    }

    static Map<String, Object> status(String status) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("data_notice", NOTICE);
        return out;
    }

    static Map<String, Object> ok() {
        return status("ok");
    }

    static Map<String, Object> error(String reason, String message) {
        Map<String, Object> out = status("error");
        out.put("reason", reason);
        out.put("message", message);
        return out;
    }
}
