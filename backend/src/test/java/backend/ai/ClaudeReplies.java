package backend.ai;

import java.util.ArrayList;
import java.util.List;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.Message;

/**
 * ============================================================================
 * @file: ClaudeReplies
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Test fixtures in the Anthropic Messages API wire format: whole replies as JSON (for loopback
 *   stubs) or parsed into SDK Messages (for mocked gateways), content blocks, error bodies and
 *   a streamed reply as server-sent events.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Pretend Claude answers, so tests never call the real AI.
 * ============================================================================
 */
public final class ClaudeReplies {

    private ClaudeReplies() {
    }

    /**
     * ============================================================================
     * @function: json
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A complete Message body with the given stop reason and content blocks (JSON objects).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One pretend AI reply.
     * ============================================================================
     */
    public static String json(String stopReason, String... blocks) {
        return "{\"id\":\"msg_test\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-haiku-5-5\","
                + "\"content\":[" + String.join(",", blocks) + "],\"stop_reason\":\"" + stopReason
                + "\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}";
    }

    /**
     * ============================================================================
     * @function: message
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   json(...) parsed into an SDK Message, as AiGateway returns it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One pretend AI reply, ready to hand to the chat.
     * ============================================================================
     */
    public static Message message(String stopReason, String... blocks) {
        try {
            return ObjectMappers.jsonMapper().readValue(json(stopReason, blocks), Message.class);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * ============================================================================
     * @function: answer
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   An end_turn reply with a thinking block (as Haiku 5.5 sends by default) and the text.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend final answer.
     * ============================================================================
     */
    public static Message answer(String text) {
        return message("end_turn", thinking(), text(text));
    }

    /**
     * ============================================================================
     * @function: text
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A text content block. The text must not need JSON escaping.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Words in a pretend reply.
     * ============================================================================
     */
    public static String text(String text) {
        return "{\"type\":\"text\",\"text\":\"" + text + "\"}";
    }

    /**
     * ============================================================================
     * @function: thinking
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A thinking block with omitted text and a signature, the model's default display.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The AI's hidden reasoning.
     * ============================================================================
     */
    public static String thinking() {
        return "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"sig\"}";
    }

    /**
     * ============================================================================
     * @function: toolUse
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A tool_use block; input is a JSON object.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The AI asking to look something up.
     * ============================================================================
     */
    public static String toolUse(String id, String name, String input) {
        return "{\"type\":\"tool_use\",\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"input\":" + input + "}";
    }

    /**
     * ============================================================================
     * @function: error
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   An API error body. The message must not need JSON escaping.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend AI failure.
     * ============================================================================
     */
    public static String error(String type, String message) {
        return "{\"type\":\"error\",\"error\":{\"type\":\"" + type + "\",\"message\":\"" + message
                + "\"},\"request_id\":\"req_test\"}";
    }

    /**
     * ============================================================================
     * @function: sse
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A streamed end_turn reply: a thinking block, then one text block sent in the given pieces.
     *   complete=false leaves out the closing events, like a stream that stalls.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend answer that arrives word by word.
     * ============================================================================
     */
    public static String sse(boolean complete, String... pieces) {
        List<String> events = new ArrayList<>();
        events.add(event("message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_test\","
                + "\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-haiku-5-5\",\"content\":[],"
                + "\"stop_reason\":null,\"stop_sequence\":null,\"usage\":{\"input_tokens\":10,\"output_tokens\":0}}}"));
        events.add(event("content_block_start", "{\"type\":\"content_block_start\",\"index\":0,"
                + "\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}}"));
        events.add(event("content_block_delta", "{\"type\":\"content_block_delta\",\"index\":0,"
                + "\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig\"}}"));
        events.add(event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}"));
        events.add(event("content_block_start", "{\"type\":\"content_block_start\",\"index\":1,"
                + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}"));
        for (String piece : pieces) {
            events.add(event("content_block_delta", "{\"type\":\"content_block_delta\",\"index\":1,"
                    + "\"delta\":{\"type\":\"text_delta\",\"text\":\"" + piece + "\"}}"));
        }
        if (complete) {
            events.add(event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":1}"));
            events.add(event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\","
                    + "\"stop_sequence\":null},\"usage\":{\"output_tokens\":5}}"));
            events.add(event("message_stop", "{\"type\":\"message_stop\"}"));
        }
        return String.join("", events);
    }

    private static String event(String name, String data) {
        return "event: " + name + "\ndata: " + data + "\n\n";
    }
}
