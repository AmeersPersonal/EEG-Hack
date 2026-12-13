package backend.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: PastedSignInTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   AuthController.complete() against a loopback token stand-in; no real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that only the address from this sign-in connects the account.
 * ============================================================================
 */
class PastedSignInTest {

    /**
     * ============================================================================
     * @function: onlyTheMatchingAddressSignsIn
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Junk, a wrong state and a missing code are refused; the matching address signs in once.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A wrong or reused paste does nothing.
     * ============================================================================
     */
    @Test
    void onlyTheMatchingAddressSignsIn() throws Exception {
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            byte[] body = "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"expires_in\":900}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        URI url = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/token");
        TokenManager tokens = new TokenManager(url, "test-client", Clock.systemUTC());
        AuthController auth = new AuthController(tokens, url, "test-client", "scope", 0);
        try {
            String state = auth.login().get("authorizationUrl").replaceAll(".*&state=([^&]+).*", "$1");
            String callback = "http://127.0.0.1:45454/callback";

            for (String bad : new String[] {"", "junk", callback + "?code=c&state=other",
                    callback + "?state=" + state, callback + "?code=%zz&state=" + state}) {
                assertThrows(ResponseStatusException.class, () -> auth.complete(Map.of("url", bad)), bad);
            }
            assertFalse(tokens.signedIn());

            auth.complete(Map.of("url", " " + callback + "?code=c&state=" + state + " "));
            assertTrue(tokens.signedIn());
            assertThrows(ResponseStatusException.class,
                    () -> auth.complete(Map.of("url", callback + "?code=c&state=" + state)));
        } finally {
            auth.stopCallbackServer();
            stub.stop(0);
        }
    }
}
