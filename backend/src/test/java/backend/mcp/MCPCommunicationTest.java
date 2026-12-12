package backend.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import backend.auth.TokenManager;
import backend.demo.DemoData;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: MCPCommunicationTest
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Both sources come back in the same shape.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proves real and demo answers are labelled.
 * ============================================================================
 */
class MCPCommunicationTest {

    /**
     * ============================================================================
     * @function: standardizesBothSources
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stubbed sources: success, lava error and Bilt failure.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Same shape for every answer.
     * ============================================================================
     */
    @Test
    void standardizesBothSources() {
        BiltConnector bilt = mock(BiltConnector.class);
        DemoData lava = mock(DemoData.class);
        MCPCommunication mcp = new MCPCommunication(bilt, mock(TokenManager.class), lava, new GapLog());
        when(lava.has("sim")).thenReturn(true);
        when(lava.call(eq("sim"), anyMap()))
                .thenReturn("{\"status\":\"ok\",\"data_notice\":\"x\",\"balance\":5}")
                .thenReturn("{\"status\":\"error\",\"reason\":\"fan_not_found\",\"message\":\"no\"}");
        when(bilt.callTool(anyString(), anyMap(), anyMap()))
                .thenReturn("{\"points\":7}")
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "down"));

        MCPCommunication.Result demo = mcp.call("sim", Map.of(), Map.of());
        assertEquals(Map.of("balance", 5), demo.data());
        assertEquals(true, demo.simulated());
        assertEquals("fan_not_found: no", mcp.call("sim", Map.of(), Map.of()).error());
        MCPCommunication.Result real = mcp.call("points", Map.of(), Map.of());
        assertEquals(Map.of("points", 7), real.data());
        assertEquals(false, real.simulated());
        assertEquals("down", mcp.call("points", Map.of(), Map.of()).error());
    }
}
