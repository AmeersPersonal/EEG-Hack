package backend.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: ChatController
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   HTTP entry point for chat. JSON only, which forces a CORS preflight for cross-site pages.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   What the app calls when a member sends a message.
 * ============================================================================
 */
@RestController
public class ChatController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChatManager chats;

    /**
     * ============================================================================
     * @function: ChatController
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    ChatController(ChatManager chats) {
        this.chats = chats;
    }

    /**
     * ============================================================================
     * @function: ChatRequest
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body: optional conversationId and required message.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member's message.
     * ============================================================================
     */
    record ChatRequest(String conversationId, String message) {
    }

    /**
     * ============================================================================
     * @function: chat
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /chat. 400 if the message is blank or over 4000 characters.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sends a message to the concierge.
     * ============================================================================
     */
    @PostMapping(path = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    ChatManager.Reply chat(@RequestBody ChatRequest request) {
        validate(request);
        return chats.chat(request.conversationId(), request.message());
    }

    /**
     * ============================================================================
     * @function: stream
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /chat/stream: one JSON object per line, {type:"delta",text}, then {type:"done",
     *   conversationId,reply} or {type:"error",message}. A failure before the first delta is an
     *   ordinary error response, as for /chat.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The answer appears as it is written.
     * ============================================================================
     */
    @PostMapping(path = "/chat/stream", consumes = MediaType.APPLICATION_JSON_VALUE)
    void stream(@RequestBody ChatRequest request, HttpServletResponse response) throws IOException {
        validate(request);
        response.setContentType("application/x-ndjson;charset=UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        try {
            ChatManager.Reply reply = chats.chat(request.conversationId(), request.message(),
                    text -> line(response, Map.of("type", "delta", "text", text)));
            Map<String, Object> done = new LinkedHashMap<>();
            done.put("type", "done");
            done.put("conversationId", reply.conversationId());
            done.put("reply", reply.reply());
            line(response, done);
        } catch (ResponseStatusException e) {
            if (!response.isCommitted()) {
                response.reset();
                throw e;
            }
            line(response, Map.of("type", "error", "message", String.valueOf(e.getReason())));
        }
    }

    /**
     * ============================================================================
     * @function: validate
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   400 if the message is blank or over 4000 characters.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks the message.
     * ============================================================================
     */
    private static void validate(ChatRequest request) {
        if (request.message() == null || request.message().isBlank() || request.message().length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "message must be 1-4000 characters");
        }
    }

    /**
     * ============================================================================
     * @function: line
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Writes and flushes one JSON line; a gone client ends the turn.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sends one piece.
     * ============================================================================
     */
    private static void line(HttpServletResponse response, Map<String, Object> event) {
        try {
            response.getOutputStream().write((JSON.writeValueAsString(event) + "\n").getBytes(StandardCharsets.UTF_8));
            response.flushBuffer();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
