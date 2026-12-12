package backend.health;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ============================================================================
 * @file: HealthControllerTest
 * @module: health
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Web-layer test for HealthController using MockMvc.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that the status check works.
 * ============================================================================
 */
@WebMvcTest(HealthController.class)
class HealthControllerTest {

    @Autowired
    private MockMvc mvc;

    /**
     * ============================================================================
     * @function: healthReturnsOk
     * @module: health
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Asserts that GET /health returns 200 and status "ok".
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Catches a broken status check before a demo.
     * ============================================================================
     */
    @Test
    void healthReturnsOk() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"));
    }
}
