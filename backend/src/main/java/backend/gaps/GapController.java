package backend.gaps;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: GapController
 * @module: gaps
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Read-only HTTP view of GapLog.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets the team show judges the roadmap live.
 * ============================================================================
 */
@RestController
public class GapController {

    private final GapLog gapLog;

    /**
     * ============================================================================
     * @function: GapController
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    GapController(GapLog gapLog) {
        this.gapLog = gapLog;
    }

    /**
     * ============================================================================
     * @function: gaps
     * @module: gaps
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /gaps. Returns every recorded gap as JSON.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the roadmap.
     * ============================================================================
     */
    @GetMapping("/gaps")
    List<GapLog.Gap> gaps() {
        return gapLog.all();
    }
}
