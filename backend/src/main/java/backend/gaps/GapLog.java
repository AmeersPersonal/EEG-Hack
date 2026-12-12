package backend.gaps;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: GapLog
 * @module: gaps
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   In-memory, de-duplicated log of missing capabilities between Bilt MCP, LAVA and
 *   Checkout. Each gap is keyed by a stable code, counts occurrences, and is logged
 *   once as structured WARN. GET /gaps returns the list. Never stores tokens or PII.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   A running list of what Bilt's APIs couldn't do for us, which becomes our
 *   product roadmap slide for the judges.
 * ============================================================================
 */
@Component
@RestController
public class GapLog {

    private static final Logger LOG = LoggerFactory.getLogger(GapLog.class);
    private static final int MAX = 200;

    public record Gap(String code, String module, String detail, long count, Instant firstSeen, Instant lastSeen) {
    }

    private final Map<String, Gap> gaps = new LinkedHashMap<>();

    /**
     * ============================================================================
     * @function: record
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Adds or bumps a gap by code. Logs a structured WARN the first time a code appears.
     *   Bounded to 200 codes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Notes one thing the integration was missing.
     * ============================================================================
     */
    public synchronized void record(String code, String module, String detail) {
        Instant now = Instant.now();
        Gap old = gaps.get(code);
        if (old == null) {
            if (gaps.size() >= MAX) {
                return;
            }
            LOG.warn("gap code={} module={} detail=\"{}\"", code, module, detail);
            gaps.put(code, new Gap(code, module, detail, 1, now, now));
        } else {
            gaps.put(code, new Gap(code, module, detail, old.count() + 1, old.firstSeen(), now));
        }
    }

    /**
     * ============================================================================
     * @function: list
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /gaps: every recorded gap, oldest first.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the roadmap list.
     * ============================================================================
     */
    @GetMapping("/gaps")
    public synchronized List<Gap> list() {
        return new ArrayList<>(gaps.values());
    }
}
