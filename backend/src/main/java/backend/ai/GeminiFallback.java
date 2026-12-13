package backend.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.anthropic.models.messages.MessageContentParam;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.TextBlockParam;

import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: GeminiFallback
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Gemini as the backup model. Decides when to use it (Claude answered 429 or 503: usage or
 *   rate limit, outage, overload, bad or missing key) and then skips Claude for a cooldown
 *   (ai.fallback-cooldown, default 2 minutes) so members do not wait through Claude's retries.
 *   Runs one turn on Gemini: the Claude-format history is copied as text only (thinking, tool
 *   calls and tool results dropped; system notes become user notes), then Gemini's own tool
 *   loop runs in its native format. The caller stores only the final text, so the conversation
 *   stays valid for Claude. Off when GEMINI_API_KEY is blank.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   If Claude is down or out of credit, the concierge keeps answering on Google Gemini.
 * ============================================================================
 */
@Component
public class GeminiFallback {

    private static final Logger log = LoggerFactory.getLogger(GeminiFallback.class);
    private static final int MAX_MODEL_CALLS = 8;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> BLOCKED = Set.of(
            "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII");

    /**
     * ============================================================================
     * @function: Answer
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Gemini's final text, or refused=true (text null) when it blocked the request.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The backup's answer.
     * ============================================================================
     */
    public record Answer(String text, boolean refused) {
    }

    private final GeminiGateway gemini;
    private final MCPCommunication mcp;
    private final Duration cooldown;
    private volatile Instant claudeBackAt = Instant.MIN;

    /**
     * ============================================================================
     * @function: GeminiFallback
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection; cooldown from ai.fallback-cooldown (ISO-8601, e.g. PT2M).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Autowired
    public GeminiFallback(GeminiGateway gemini, MCPCommunication mcp,
                          @Value("${ai.fallback-cooldown:PT2M}") Duration cooldown) {
        this.gemini = gemini;
        this.mcp = mcp;
        this.cooldown = cooldown;
    }

    /**
     * ============================================================================
     * @function: disabled
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A fallback that never takes over (no Gemini key). For tests and callers without a backup.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Claude only.
     * ============================================================================
     */
    public static GeminiFallback disabled() {
        return new GeminiFallback(new GeminiGateway("", "http://127.0.0.1", "none"), null, Duration.ZERO);
    }

    /**
     * ============================================================================
     * @function: active
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True during the cooldown after a Claude failure (and Gemini is configured): skip Claude.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The backup is answering for now.
     * ============================================================================
     */
    public boolean active() {
        return gemini.configured() && Instant.now().isBefore(claudeBackAt);
    }

    /**
     * ============================================================================
     * @function: takeOver
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Given Claude's failure, true if Gemini should answer instead: Gemini is configured and
     *   the status is 429 or 503. Starts the cooldown. Other failures (502: a rejected request or
     *   an unusable answer) are not Claude being out of service and are passed on.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Switches to the backup only when Claude itself is unavailable.
     * ============================================================================
     */
    public boolean takeOver(ResponseStatusException claudeFailure) {
        int status = claudeFailure.getStatusCode().value();
        if (!gemini.configured() || status != 429 && status != 503) {
            return false;
        }
        claudeBackAt = Instant.now().plus(cooldown);
        log.warn("Claude unavailable (http={}); answering with Gemini, Claude tried again in {}", status, cooldown);
        return true;
    }

    /**
     * ============================================================================
     * @function: answer
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one turn on Gemini: history (Claude format, ending with this turn's user message)
     *   copied as text, then up to 8 model calls with tools run through MCPCommunication.
     *   onText (may be null) streams the answer. Errors are Gemini's 429/502/503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The backup answers, looking things up just like Claude would.
     * ============================================================================
     */
    public Answer answer(String system, List<MessageParam> history, List<BiltConnector.McpTool> tools,
                         Consumer<String> onText, Map<String, String> turnCache) {
        List<JsonNode> contents = contents(history);
        for (int call = 0; call < MAX_MODEL_CALLS; call++) {
            JsonNode response = onText == null ? gemini.complete(system, contents, tools)
                    : gemini.stream(system, contents, tools, onText);
            JsonNode candidate = response.path("candidates").path(0);
            String finish = candidate.path("finishReason").asString("");
            if (response.path("promptFeedback").has("blockReason") || BLOCKED.contains(finish)) {
                return new Answer(null, true);
            }
            if (finish.equals("MAX_TOKENS")) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "The answer was cut off; try a narrower question.");
            }
            JsonNode content = candidate.path("content");
            List<JsonNode> calls = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            for (JsonNode part : content.path("parts")) {
                if (part.has("functionCall")) {
                    calls.add(part.path("functionCall"));
                } else if (!part.path("thought").asBoolean(false)) {
                    text.append(part.path("text").asString(""));
                }
            }
            if (!finish.equals("STOP") || calls.isEmpty() && text.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The AI gave no usable answer; try again.");
            }
            contents.add(content);
            if (calls.isEmpty()) {
                return new Answer(text.toString(), false);
            }
            contents.add(JSON.valueToTree(Map.of("role", "user",
                    "parts", calls.stream().map(use -> runTool(use, turnCache)).toList())));
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The concierge took too many steps; try again.");
    }

    /**
     * ============================================================================
     * @function: contents
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Claude history to Gemini contents, text only: user and assistant text blocks kept,
     *   thinking, tool_use and tool_result dropped, a system message becomes a user part
     *   "[System note] ...". Empty messages are skipped and neighbours with the same role merged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Gemini sees what was said so far, without Claude's internals.
     * ============================================================================
     */
    static List<JsonNode> contents(List<MessageParam> history) {
        List<Map<String, Object>> merged = new ArrayList<>();
        for (MessageParam message : history) {
            String role;
            String text;
            if (message.isSystem()) {
                var content = message.asSystem().content();
                role = "user";
                text = "[System note] " + content.string().orElseGet(() -> content.blocks().orElse(List.of())
                        .stream().map(TextBlockParam::text).collect(Collectors.joining("\n")));
            } else if (message.isAssistant()) {
                role = "model";
                text = text(message.asAssistant().content());
            } else {
                role = "user";
                text = text(message.asUser().content());
            }
            if (text.isBlank()) {
                continue;
            }
            Map<String, Object> last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && role.equals(last.get("role"))) {
                @SuppressWarnings("unchecked")
                List<Map<String, String>> parts = (List<Map<String, String>>) last.get("parts");
                parts.add(Map.of("text", text));
            } else {
                Map<String, Object> next = new LinkedHashMap<>();
                next.put("role", role);
                next.put("parts", new ArrayList<>(List.of(Map.of("text", text))));
                merged.add(next);
            }
        }
        List<JsonNode> contents = new ArrayList<>();
        merged.forEach(content -> contents.add(JSON.valueToTree(content)));
        return contents;
    }

    /**
     * ============================================================================
     * @function: text
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The plain text of a message's content: the string, or its text blocks joined.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Plumbing.
     * ============================================================================
     */
    private static String text(MessageContentParam content) {
        return content.string().orElseGet(() -> content.contentBlockParams().orElse(List.of()).stream()
                .flatMap(block -> block.text().stream()).map(TextBlockParam::text)
                .collect(Collectors.joining("\n")));
    }

    /**
     * ============================================================================
     * @function: runTool
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Executes one Gemini functionCall through MCPCommunication; failures go back to the model
     *   as an error in its functionResponse.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Looks something up, and says so honestly when it can't.
     * ============================================================================
     */
    private Map<String, Object> runTool(JsonNode use, Map<String, String> turnCache) {
        String name = use.path("name").asString("");
        @SuppressWarnings("unchecked")
        Map<String, Object> input = use.has("args") ? JSON.convertValue(use.path("args"), Map.class) : Map.of();
        MCPCommunication.Result outcome = mcp.call(name, input, turnCache);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("source", outcome.source().name());
        response.put("simulated", outcome.simulated());
        response.put(outcome.ok() ? "result" : "error", outcome.ok() ? outcome.data() : outcome.error());
        Map<String, Object> result = new LinkedHashMap<>();
        if (use.has("id")) {
            result.put("id", use.path("id").asString());
        }
        result.put("name", name);
        result.put("response", response);
        return Map.of("functionResponse", result);
    }
}
