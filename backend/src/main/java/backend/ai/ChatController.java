package backend.ai;

import org.springframework.http.HttpStatus;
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
 *   POST /chat {conversationId?, message} -> ChatManager.Reply. Rejects empty or
 *   over-4000-character messages with 400. Errors from Gemini/MCP pass through as their
 *   ResponseStatusException status and reason.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The chat box: the member types, the concierge answers.
 * ============================================================================
 */
@RestController
public class ChatController {

    record ChatRequest(String conversationId, String message) {
    }

    private final ChatManager chat;

    /**
     * ============================================================================
     * @function: ChatController
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects ChatManager.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up the chat.
     * ============================================================================
     */
    public ChatController(ChatManager chat) {
        this.chat = chat;
    }

    /**
     * ============================================================================
     * @function: chat
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Validates the message and runs one concierge turn.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sends one message and returns the concierge's answer.
     * ============================================================================
     */
    @PostMapping("/chat")
    public ChatManager.Reply chat(@RequestBody ChatRequest request) {
        String message = request.message() == null ? "" : request.message().strip();
        if (message.isEmpty() || message.length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Send a message of 1 to 4000 characters.");
        }
        return chat.chat(request.conversationId(), message);
    }
}
