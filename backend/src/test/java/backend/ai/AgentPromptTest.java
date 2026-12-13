package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: AgentPromptTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   The shipped AGENT.md loads, its comments are stripped, and HARD_RULES always follow it.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the concierge's personality file is used and cannot switch off its safety rules.
 * ============================================================================
 */
class AgentPromptTest {

    /**
     * ============================================================================
     * @function: shippedFileIsPersonaThenHardRules
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   System text starts with AGENT.md's first line, has no comment text, ends with HARD_RULES.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The AI gets the persona and the rules, never the team's notes.
     * ============================================================================
     */
    @Test
    void shippedFileIsPersonaThenHardRules() {
        String system = ChatManager.systemPrompt();
        assertTrue(system.startsWith("You are the Bilt concierge"), system);
        assertFalse(system.contains("<!--"));
        assertFalse(system.contains("Edit freely"));
        assertTrue(system.endsWith(ChatManager.HARD_RULES));
    }

    /**
     * ============================================================================
     * @function: commentsAreStripped
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Multi-line and inline comments go; CRLF becomes LF; the rest is trimmed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Notes anywhere in the file stay private to the team.
     * ============================================================================
     */
    @Test
    void commentsAreStripped() {
        assertEquals("Be brief.\nBe kind.",
                ChatManager.agentPrompt("<!--\r\nnote\r\n-->\r\nBe brief.\r\nBe kind.<!-- x -->\r\n"));
    }

    /**
     * ============================================================================
     * @function: onlyCommentsFails
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A file with nothing outside comments throws IllegalStateException.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A blanked personality file stops the app at startup instead of a silent bland bot.
     * ============================================================================
     */
    @Test
    void onlyCommentsFails() {
        assertThrows(IllegalStateException.class, () -> ChatManager.agentPrompt("<!-- all notes -->\n  "));
    }
}
