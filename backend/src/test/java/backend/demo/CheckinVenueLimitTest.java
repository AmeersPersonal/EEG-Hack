package backend.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.lavamock.DataPaths;

/**
 * ============================================================================
 * @file: CheckinVenueLimitTest
 * @module: demo
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Drives POST /demo/fans/{id}/checkins through a standalone MockMvc over temp copies of the
 *   seeds. No application context and no network.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the demo app cannot store oversized venue text in a fan's records.
 * ============================================================================
 */
class CheckinVenueLimitTest {

    @TempDir
    Path tmp;

    private MockMvc mvc;

    /**
     * ============================================================================
     * @function: setUp
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Copies the seeds into the temp directory and serves the controller over it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A throwaway copy of the demo data for each test.
     * ============================================================================
     */
    @BeforeEach
    void setUp() throws Exception {
        for (String file : new String[] {DataPaths.SQL_FILE, DataPaths.JSON_FILE}) {
            Files.copy(Path.of("..", "mock-data", file), tmp.resolve(file));
        }
        mvc = MockMvcBuilders.standaloneSetup(new DemoController(new DemoData(true, tmp.toString()))).build();
    }

    /**
     * ============================================================================
     * @function: venueOverTheLimitIs400AndNotSaved
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   After one good check-in, 201 and 200,000 characters answer 400 invalid_venue and the
     *   working JSON stays byte for byte the same.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The app gets a clear "bad request" and nothing is written.
     * ============================================================================
     */
    @Test
    void venueOverTheLimitIs400AndNotSaved() throws Exception {
        checkin("a".repeat(200)).andExpect(status().isOk());
        Path working = tmp.resolve(DataPaths.JSON_LOCAL_FILE);
        String before = Files.readString(working);

        for (int length : new int[] {201, 200_000}) {
            checkin("a".repeat(length))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value("error"))
                    .andExpect(jsonPath("$.reason").value("invalid_venue"))
                    .andExpect(jsonPath("$.data_notice").exists());
        }

        assertEquals(before, Files.readString(working));
    }

    /**
     * ============================================================================
     * @function: checkin
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POSTs a check-in for LVA-2001 with the X-Concierge header.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One demo check-in.
     * ============================================================================
     */
    private ResultActions checkin(String venue) throws Exception {
        return mvc.perform(post("/demo/fans/LVA-2001/checkins").header("X-Concierge", "1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"venue\":\"" + venue + "\"}"));
    }
}
