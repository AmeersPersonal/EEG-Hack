package backend.ai;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.Timeout;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicInvalidDataException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.CredentialResolutionException;
import com.anthropic.errors.NoCredentialsException;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageContentParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.TextBlock;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;

import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: AiGateway
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Single point of contact with Claude (Anthropic Messages API, official Java SDK). Default
 *   model claude-haiku-5-5 with adaptive thinking (the model's default) at effort "low". The SDK
 *   retries 408/409/429/5xx and connection errors twice. The API key stays server-side; failures
 *   are logged at WARN (status, error type, request id, message without the key) and mapped to
 *   fixed client messages that carry none of Anthropic's text. Also holds the helpers both chat
 *   loops share: reading text and tool calls from a reply, and packing a tool result.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Connects the concierge to Claude and says plainly why when it cannot answer.
 * ============================================================================
 */
@Component
public class AiGateway {

    private static final Logger log = LoggerFactory.getLogger(AiGateway.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_LOGGED_CHARS = 300;
    private static final long MAX_TOKENS = 16000L;
    private static final String NOT_SET_UP =
            "The AI service is not set up: set ANTHROPIC_API_KEY (or run ant auth login).";
    private static final String BAD_KEY = "The AI service did not accept the API key. Check ANTHROPIC_API_KEY.";
    private static final String DOWN = "The AI service is temporarily unavailable; try again.";
    private static final String UNREADABLE = "The AI service sent an unreadable reply; try again.";

    private final AnthropicClient client;
    /** Why there is no client (NOT_SET_UP or BAD_KEY); null when there is one. */
    private final String unavailable;
    private final String apiKey;
    private final String model;
    private final String effort;

    /**
     * ============================================================================
     * @function: AiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds the SDK client. ANTHROPIC_API_KEY comes in as a Spring property (so it can live in
     *   .env); when blank the SDK's own lookup is used (env vars, then an `ant auth login`
     *   profile). The app starts without credentials; requests then fail with 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Autowired
    public AiGateway(@Value("${anthropic.api-key:}") String apiKey,
                     @Value("${anthropic.base-url:}") String baseUrl,
                     @Value("${anthropic.model}") String model,
                     @Value("${anthropic.effort:low}") String effort) {
        this(apiKey, baseUrl, model, effort, 2, Duration.ofSeconds(120), true);
    }

    /**
     * ============================================================================
     * @function: AiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Test constructor: retries, the per-request time limit (which also caps a streamed answer)
     *   and whether a blank key falls back to the SDK's environment lookup are set by the caller.
     *   A key with a character outside printable ASCII is refused here, because the HTTP client's
     *   error for it would quote the key. A blank effort leaves the model's default.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    AiGateway(String apiKey, String baseUrl, String model, String effort, int maxRetries, Duration limit,
              boolean environmentLookup) {
        this.apiKey = apiKey == null ? "" : apiKey.strip();
        this.model = model;
        this.effort = effort == null ? "" : effort.strip();
        AnthropicClient built = null;
        String reason = null;
        if (!this.apiKey.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            log.warn("Claude not set up: ANTHROPIC_API_KEY has characters that cannot be sent");
            reason = BAD_KEY;
        } else if (this.apiKey.isEmpty() && !(environmentLookup && credentialsAvailable())) {
            // Without this check the SDK sends member messages to the API unauthenticated (seen: 401).
            log.warn("Claude not set up: no ANTHROPIC_API_KEY and no other Anthropic credentials found");
            reason = NOT_SET_UP;
        } else {
            try {
                AnthropicOkHttpClient.Builder builder = AnthropicOkHttpClient.builder();
                if (this.apiKey.isEmpty()) {
                    builder.fromEnv();
                } else {
                    builder.apiKey(this.apiKey);
                }
                if (baseUrl != null && !baseUrl.isBlank()) {
                    builder.baseUrl(baseUrl);
                }
                built = builder.maxRetries(maxRetries)
                        .timeout(Timeout.builder().connect(Duration.ofSeconds(5)).request(limit).build())
                        .build();
            } catch (RuntimeException e) {
                // No usable credentials: start anyway and answer 503 on each request.
                log.warn("Claude client not created: {}", e.getClass().getSimpleName());
                reason = NOT_SET_UP;
            }
        }
        this.client = built;
        this.unavailable = reason;
    }

    /**
     * ============================================================================
     * @function: credentialsAvailable
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if the SDK's own lookup has something to find: ANTHROPIC_API_KEY, ANTHROPIC_AUTH_TOKEN,
     *   ANTHROPIC_PROFILE or workload identity env vars, or an `ant auth login` config directory.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Never sends a member's message to the AI without a key.
     * ============================================================================
     */
    private static boolean credentialsAvailable() {
        for (String name : List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_PROFILE",
                "ANTHROPIC_FEDERATION_RULE_ID")) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return true;
            }
        }
        String configHome = System.getenv("XDG_CONFIG_HOME");
        java.nio.file.Path config = configHome != null && !configHome.isBlank()
                ? java.nio.file.Path.of(configHome, "anthropic")
                : java.nio.file.Path.of(System.getProperty("user.home"), ".config", "anthropic");
        return java.nio.file.Files.isDirectory(config);
    }

    /**
     * ============================================================================
     * @function: complete
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One non-streaming Messages call. Returns the reply; read content blocks by type (thinking
     *   blocks may come first). Failures are logged and thrown as 429, 502 or 503 (see failure).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks the AI for the next step of the conversation.
     * ============================================================================
     */
    public Message complete(String system, List<MessageParam> history, List<BiltConnector.McpTool> tools) {
        MessageCreateParams params = params(system, history, tools);
        long started = System.nanoTime();
        try {
            Message reply = client().messages().create(params);
            logCall(started, tools.size(), reply);
            return reply;
        } catch (AnthropicException e) {
            throw failure(e);
        }
    }

    /**
     * ============================================================================
     * @function: stream
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Like complete(), streamed: each piece of answer text (not thinking) goes to onText as it
     *   arrives, and the events are accumulated into the same Message complete() returns. The SDK
     *   retries only before the stream starts; the request time limit cuts off a stalled stream.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the answer while it is being written.
     * ============================================================================
     */
    public Message stream(String system, List<MessageParam> history, List<BiltConnector.McpTool> tools,
                          Consumer<String> onText) {
        MessageCreateParams params = params(system, history, tools);
        long started = System.nanoTime();
        MessageAccumulator accumulator = MessageAccumulator.create();
        try (StreamResponse<RawMessageStreamEvent> events = client().messages().createStreaming(params)) {
            events.stream().forEach(event -> {
                accumulator.accumulate(event);
                event.contentBlockDelta().flatMap(delta -> delta.delta().text())
                        .ifPresent(text -> onText.accept(text.text()));
            });
            Message reply = accumulator.message();
            logCall(started, tools.size(), reply);
            return reply;
        } catch (AnthropicException e) {
            throw failure(e);
        } catch (IllegalStateException e) {
            // The accumulator saw no message_stop: the stream ended early.
            log.warn("Claude stream ended before the reply was complete");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        }
    }

    /**
     * ============================================================================
     * @function: params
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The request: model, 16000 max tokens, system text, history, tools, top-level automatic
     *   prompt caching (the growing conversation is re-read from cache each call) and the effort
     *   level. Thinking is left unset, which is adaptive on this model. 503 without a client.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Packs the question for the model.
     * ============================================================================
     */
    private MessageCreateParams params(String system, List<MessageParam> history,
                                       List<BiltConnector.McpTool> tools) {
        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(model)
                .maxTokens(MAX_TOKENS)
                .system(system)
                .messages(history)
                .cacheControl(CacheControlEphemeral.builder().build());
        if (!effort.isEmpty()) {
            builder.outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort)).build());
        }
        tools.forEach(tool -> builder.addTool(declaration(tool)));
        return builder.build();
    }

    /**
     * ============================================================================
     * @function: client
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The SDK client, or 503 if it could not be created: no credentials, or a key that cannot
     *   be sent. No request is made.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says the AI is not set up instead of crashing.
     * ============================================================================
     */
    private AnthropicClient client() {
        if (client == null) {
            log.warn("Claude not called: {}", unavailable);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, unavailable);
        }
        return client;
    }

    /**
     * ============================================================================
     * @function: logCall
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Counts and times only: never the prompt or the answer. outputTokens includes thinking.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows where chat time goes.
     * ============================================================================
     */
    private void logCall(long started, int tools, Message reply) {
        var usage = reply.usage();
        log.info("Claude call: model={} ms={} tools={} stop={} inputTokens={} cacheReadTokens={} "
                        + "cacheWriteTokens={} outputTokens={}", model, (System.nanoTime() - started) / 1_000_000,
                tools, reply.stopReason().map(Object::toString).orElse("-"), usage.inputTokens(),
                usage.cacheReadInputTokens().orElse(0L), usage.cacheCreationInputTokens().orElse(0L),
                usage.outputTokens());
    }

    /**
     * ============================================================================
     * @function: declaration
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Converts an MCP tool to a Claude tool, passing its JSON Schema properties and required
     *   list through. A tool without a schema takes no arguments.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells the AI what it can look up.
     * ============================================================================
     */
    static Tool declaration(BiltConnector.McpTool tool) {
        Map<String, Object> schema = tool.inputSchema() == null ? Map.of() : tool.inputSchema();
        Tool.InputSchema.Builder input = Tool.InputSchema.builder()
                .properties(JsonValue.from(schema.getOrDefault("properties", Map.of())));
        if (schema.get("required") instanceof List<?> required) {
            required.forEach(name -> input.addRequired(String.valueOf(name)));
        }
        return Tool.builder()
                .name(tool.name())
                .description(tool.description() == null ? "" : tool.description())
                .inputSchema(input.build())
                .build();
    }

    /**
     * ============================================================================
     * @function: text
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The reply's text blocks joined; thinking and tool-use blocks are skipped.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the concierge said.
     * ============================================================================
     */
    public static String text(Message reply) {
        return reply.content().stream().flatMap(block -> block.text().stream()).map(TextBlock::text)
                .collect(Collectors.joining());
    }

    /**
     * ============================================================================
     * @function: toolCalls
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The reply's tool_use blocks, in order.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the concierge wants to look up.
     * ============================================================================
     */
    public static List<ToolUseBlock> toolCalls(Message reply) {
        return reply.content().stream().flatMap(block -> block.toolUse().stream()).toList();
    }

    /**
     * ============================================================================
     * @function: runTool
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one tool_use through MCPCommunication and returns its tool_result: JSON with source,
     *   simulated and result or error; is_error set on failure. Never throws for a tool failure.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Looks something up, and says so honestly when it can't.
     * ============================================================================
     */
    public static ContentBlockParam runTool(ToolUseBlock use, MCPCommunication mcp, Map<String, String> turnCache) {
        @SuppressWarnings("unchecked")
        Map<String, Object> input = use._input().convert(Map.class);
        MCPCommunication.Result outcome = mcp.call(use.name(), input == null ? Map.of() : input, turnCache);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("source", outcome.source().name());
        response.put("simulated", outcome.simulated());
        response.put(outcome.ok() ? "result" : "error", outcome.ok() ? outcome.data() : outcome.error());
        return ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                .toolUseId(use.id())
                .content(JSON.writeValueAsString(response))
                .isError(!outcome.ok())
                .build());
    }

    /**
     * ============================================================================
     * @function: withoutThinking
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Copy of a history with thinking and redacted_thinking blocks removed from every assistant
     *   turn. Needed when the tool list changes mid-conversation: a thinking block is valid only
     *   while everything sent before it (tools, system, messages) is unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps a chat working when Bilt comes back online partway through.
     * ============================================================================
     */
    static List<MessageParam> withoutThinking(List<MessageParam> history) {
        return history.stream().map(message -> message.assistant()
                .flatMap(assistant -> assistant.content().contentBlockParams().map(blocks ->
                        MessageParam.ofAssistant(assistant.toBuilder()
                                .content(MessageContentParam.ofContentBlockParams(blocks.stream()
                                        .filter(block -> !block.isThinking() && !block.isRedactedThinking())
                                        .toList()))
                                .build())))
                .orElse(message)).toList();
    }

    /**
     * ============================================================================
     * @function: failure
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   SDK exception (after its retries) to the client error, logged at WARN: 401/403 and 404 are
     *   503 naming the setting; 429 and a 400 "credit balance is too low" are 429 (so the Gemini
     *   backup takes over); 5xx/529, timeouts and network errors are 503; missing
     *   credentials 503; an unreadable reply 502; any other status 502. None of Anthropic's text is
     *   passed to the client.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says what actually went wrong and what to do about it.
     * ============================================================================
     */
    private ResponseStatusException failure(AnthropicException e) {
        if (e instanceof AnthropicServiceException service) {
            int status = service.statusCode();
            log.warn("Claude request failed: http={} type={} requestId={} message={}", status,
                    service.type().map(Object::toString).orElse("-"), service.requestId().orElse("-"),
                    forLog(service.apiMessage().orElse("-")));
            if (status == 401 || status == 403) {
                return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, BAD_KEY, e);
            }
            if (status == 404) {
                return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "The AI model was not found. Check ANTHROPIC_MODEL.", e);
            }
            if (status == 429) {
                return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "The AI service is busy; retry shortly.", e);
            }
            if (status == 400 && service.apiMessage().orElse("").toLowerCase(java.util.Locale.ROOT).contains("credit balance")) {
                // Out of credit is a usage limit, not a bad request: 429, so the backup takes over.
                return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "The AI service's usage limit is reached; try again later.", e);
            }
            if (status >= 500 || status == 408) {
                return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
            }
            return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The AI service rejected the request.", e);
        }
        log.warn("Claude request failed: {}", forLog(e.getClass().getSimpleName() + ": " + e.getMessage()));
        if (e instanceof NoCredentialsException || e instanceof CredentialResolutionException) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, NOT_SET_UP, e);
        }
        if (e instanceof AnthropicInvalidDataException) {
            return new ResponseStatusException(HttpStatus.BAD_GATEWAY, UNREADABLE, e);
        }
        if (e instanceof AnthropicIoException) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        }
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
    }

    /**
     * ============================================================================
     * @function: forLog
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Redacts the API key, collapses whitespace to keep one log line, then truncates to 300
     *   characters. Redaction comes first so a cut cannot leave part of the key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps the secret out of the logs.
     * ============================================================================
     */
    private String forLog(String text) {
        String safe = String.valueOf(text);
        if (apiKey != null && !apiKey.isEmpty()) {
            safe = safe.replace(apiKey, "[redacted]");
        }
        safe = safe.replaceAll("\\s+", " ");
        return safe.length() <= MAX_LOGGED_CHARS ? safe : safe.substring(0, MAX_LOGGED_CHARS);
    }
}
