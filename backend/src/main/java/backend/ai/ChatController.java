package backend.ai;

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
        if (request.message() == null || request.message().isBlank() || request.message().length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "message must be 1-4000 characters");
        }
        return chats.chat(request.conversationId(), request.message());
    }
}
