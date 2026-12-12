package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: PkceTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Checks the S256 challenge against the RFC 7636 appendix B vector.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof the sign-in protection follows the standard.
 * ============================================================================
 */
class PkceTest {

    /**
     * ============================================================================
     * @function: matchesRfcVector
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Known verifier must produce the known challenge.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sign-in will be accepted by Bilt.
     * ============================================================================
     */
    @Test
    void matchesRfcVector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                AuthController.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }
}
