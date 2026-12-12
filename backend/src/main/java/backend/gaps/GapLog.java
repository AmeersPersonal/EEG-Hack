package backend.gaps;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * ============================================================================
 * @file: GapLog
 * @module: gaps
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Thread-safe in-memory registry of missing capabilities, keyed by id. Never pass PII or tokens.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The product roadmap we can show Bilt: what was missing and how often it mattered.
 * ============================================================================
 */
@Component
public class GapLog {

    private static final Logger log = LoggerFactory.getLogger(GapLog.class);

    /**
     * ============================================================================
     * @function: Gap
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One gap: id, area, description, hit count and first-seen time.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A single roadmap item.
     * ============================================================================
     */
    public record Gap(String id, String area, String description, int count, Instant firstSeen) {
    }

    private final Map<String, Gap> gaps = new LinkedHashMap<>();

    /**
     * ============================================================================
     * @function: GapLog
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Seeds the gaps already known from the Bilt API documentation.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The roadmap starts with what we learned while building.
     * ============================================================================
     */
    public GapLog() {
        record("checkout.no-cancel", "checkout",
                "The Checkout SDK partner API has no cancel call; an abandoned session stays open until it expires.");
        record("checkout.no-split", "checkout",
                "A checkout session cannot split a payment between Bilt and LAVA or apply a points discount.");
        record("lava.no-payments-api", "checkout",
                "No LAVA payment or points API is available; LAVA payouts and points are a local ledger.");
        record("suggestions.no-peer-data", "ai",
                "No product catalogue or anonymized purchase history of similar members is available; suggestions use sample data.");
        record("lava.no-feed", "adapters",
                "No LAVA event or venue feed is available; the concierge uses labelled sample data.");
        record("mcp.tools-undocumented", "mcp",
                "Member MCP tool names and schemas are not published; they are discovered after sign-in.");
        record("checkout.no-partner-earn", "checkout",
                "A checkout session cannot name the neighborhood merchant it paid or credit Bilt Points at that "
                        + "merchant's multiplier, and no API credits LAVA team points; dining-partner earning is simulated.");
        record("lava.partners-not-in-bilt", "gameday",
                "LAVA dining partners have no Bilt merchant id; the game-day plan finds real restaurants by "
                        + "searching Bilt near the venue for the partner's cuisine.");
    }

    /**
     * ============================================================================
     * @function: record
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Adds a gap or increments its count, and writes one structured log line.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Notes that something a member needed was not available.
     * ============================================================================
     */
    public synchronized void record(String id, String area, String description) {
        Gap gap = gaps.merge(id, new Gap(id, area, description, 1, Instant.now()),
                (old, ignored) -> new Gap(old.id(), old.area(), old.description(), old.count() + 1, old.firstSeen()));
        log.info("gap id={} area={} count={} description=\"{}\"", id, area, gap.count(), description);
    }

    /**
     * ============================================================================
     * @function: all
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Snapshot of all gaps in first-seen order.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The current roadmap list.
     * ============================================================================
     */
    public synchronized List<Gap> all() {
        return new ArrayList<>(gaps.values());
    }
}
