package backend.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import backend.mcp.BiltConnector;

/**
 * ============================================================================
 * @file: GeminiGateway
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   The BACKUP model: single point of contact with the Google Gemini API (REST generateContent),
 *   used only through GeminiFallback when Claude (AiGateway) is out of service. Messages are raw
 *   JSON so thought signatures are replayed exactly. The API key stays server-side and is sent
 *   only in the x-goog-api-key header. Failures are logged at WARN without the key or the
 *   request, and mapped to fixed client messages that carry none of Google's text.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Keeps the concierge answering on Google Gemini when Claude is unavailable.
 * ============================================================================
 */
@Component
public class GeminiGateway {

    private static final Logger log = LoggerFactory.getLogger(GeminiGateway.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_LOGGED_CHARS = 300;
    private static final String BAD_KEY = "The AI service did not accept the API key. Check GEMINI_API_KEY.";
    private static final String DOWN = "The AI service is temporarily unavailable; try again.";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String apiKey;
    private final URI url;
    private final String model;
    private final URI streamUrl;
    private final String thinkingLevel;
    /** Longest a streamed answer may take; the request timeout covers only the wait for its start. */
    Duration streamLimit = Duration.ofSeconds(120);

    /**
     * ============================================================================
     * @function: GeminiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds the model URL. The app starts without a key; requests then fail with 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Autowired
    public GeminiGateway(@Value("${gemini.api-key:}") String apiKey,
                     @Value("${gemini.base-url}") String baseUrl,
                     @Value("${gemini.model}") String model,
                     @Value("${gemini.thinking-level:}") String thinkingLevel) {
        this.apiKey = apiKey;
        this.model = model;
        this.url = URI.create(baseUrl + "/v1beta/models/" + model + ":generateContent");
        this.streamUrl = URI.create(baseUrl + "/v1beta/models/" + model + ":streamGenerateContent?alt=sse");
        this.thinkingLevel = thinkingLevel;
    }

    /**
     * ============================================================================
     * @function: GeminiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The model's default thinking level.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    GeminiGateway(String apiKey, String baseUrl, String model) {
        this(apiKey, baseUrl, model, "");
    }

    /**
     * ============================================================================
     * @function: configured
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True when GEMINI_API_KEY is set; without it there is no backup to fall back to.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Is the backup AI switched on?
     * ============================================================================
     */
    public boolean configured() {
        return !apiKey.isBlank();
    }

    /**
     * ============================================================================
     * @function: complete
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One non-streaming generateContent call with store=false. Retries 429/502/503/504 twice,
     *   except a spent daily quota. Returns the response body. Every failure is logged at WARN and
     *   thrown as 429, 502 or 503 (see failure); a 200 that is not a JSON object is 502.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks the AI for the next step of the conversation.
     * ============================================================================
     */
    public JsonNode complete(String system, List<JsonNode> history, List<BiltConnector.McpTool> tools) {
        HttpRequest request = request(url, system, history, tools);
        try {
            for (int attempt = 0; ; attempt++) {
                long started = System.nanoTime();
                HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                JsonNode reply = parse(response.body());
                logCall(status, started, attempt, tools.size(), reply);
                if (status == 200 && reply.isObject()) {
                    return reply;
                }
                if (status == 200) {
                    log.warn("Gemini request failed: http=200 with a reply that is not a JSON object");
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "The AI service sent an unreadable reply; try again.");
                }
                JsonNode error = reply.path("error");
                log.warn("Gemini request failed: http={} status={} message={}", status,
                        forLog(error.path("status").asString("-")), forLog(error.path("message").asString("-")));
                boolean retryable = status == 429 && !isDailyQuota(error) || status >= 502 && status <= 504;
                if (retryable && attempt < 2) {
                    Thread.sleep(1000L << attempt);
                    continue;
                }
                throw failure(status, error);
            }
        } catch (IOException e) {
            log.warn("Gemini request failed: {}", forLog(e.toString()));
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        }
    }

    /**
     * ============================================================================
     * @function: send
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   http.send that tries a connection up to 3 times. Only a connect timeout is retried: nothing
     *   was sent, so the model cannot be asked twice.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A flaky network no longer fails the chat on the first try.
     * ============================================================================
     */
    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return http.send(request, handler);
            } catch (HttpConnectTimeoutException e) {
                if (attempt >= 3) {
                    throw e;
                }
                log.warn("Gemini connection timed out; attempt {} of 3", attempt + 1);
            }
        }
    }

    /**
     * ============================================================================
     * @function: request
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The POST for either endpoint; 503 if the key is missing or unsendable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Packs the question for the model.
     * ============================================================================
     */
    private HttpRequest request(URI target, String system, List<JsonNode> history, List<BiltConnector.McpTool> tools) {
        if (apiKey.isBlank()) {
            log.warn("Gemini not called: GEMINI_API_KEY is not set");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI service is not set up: GEMINI_API_KEY is not set.");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system))));
        body.put("contents", history);
        if (!tools.isEmpty()) {
            body.put("tools", List.of(Map.of("functionDeclarations", tools.stream().map(GeminiGateway::declaration).toList())));
        }
        body.put("generationConfig", thinkingLevel.isBlank() ? Map.of("maxOutputTokens", 16000)
                : Map.of("maxOutputTokens", 16000, "thinkingConfig", Map.of("thinkingLevel", thinkingLevel)));
        body.put("store", false);
        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(120))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        try {
            builder.header("x-goog-api-key", apiKey);
        } catch (IllegalArgumentException e) {
            // The JDK's message quotes the whole key, so the exception is dropped here.
            log.warn("Gemini not called: GEMINI_API_KEY has characters that cannot be sent");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, BAD_KEY);
        }
        return builder.build();
    }

    /**
     * ============================================================================
     * @function: stream
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Like complete(), over SSE: each piece of answer text goes to onText as it arrives, and the
     *   chunks are returned joined in complete()'s shape. Retries only before any text; a lost
     *   connection is 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the answer while it is being written.
     * ============================================================================
     */
    public JsonNode stream(String system, List<JsonNode> history, List<BiltConnector.McpTool> tools,
                           Consumer<String> onText) {
        HttpRequest request = request(streamUrl, system, history, tools);
        try {
            for (int attempt = 0; ; attempt++) {
                long started = System.nanoTime();
                HttpResponse<Stream<String>> response = send(request, HttpResponse.BodyHandlers.ofLines());
                int status = response.statusCode();
                try (Stream<String> lines = response.body()) {
                    if (status == 200) {
                        // Closing the body unblocks a read on a stalled stream
                        CompletableFuture<Void> finished = new CompletableFuture<>();
                        finished.orTimeout(streamLimit.toMillis(), TimeUnit.MILLISECONDS).exceptionally(late -> {
                            lines.close();
                            return null;
                        });
                        JsonNode reply;
                        try {
                            reply = join(lines.iterator(), onText);
                        } finally {
                            finished.complete(null);
                        }
                        logCall(status, started, attempt, tools.size(), reply);
                        return reply;
                    }
                    JsonNode error = parse(lines.collect(Collectors.joining("\n"))).path("error");
                    log.warn("Gemini request failed: http={} status={} message={}", status,
                            forLog(error.path("status").asString("-")), forLog(error.path("message").asString("-")));
                    boolean retryable = status == 429 && !isDailyQuota(error) || status >= 502 && status <= 504;
                    if (!retryable || attempt >= 2) {
                        throw failure(status, error);
                    }
                }
                Thread.sleep(1000L << attempt);
            }
        } catch (IOException e) {
            log.warn("Gemini request failed: {}", forLog(e.toString()));
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
        }
    }

    /**
     * ============================================================================
     * @function: join
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Folds SSE chunks into one reply, keeping every part (thought signatures included).
     *   A failed read is 503, an error chunk or no usable chunk 502.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Puts the pieces of an answer together.
     * ============================================================================
     */
    private JsonNode join(Iterator<String> lines, Consumer<String> onText) {
        List<JsonNode> parts = new ArrayList<>();
        Map<String, Object> candidate = new LinkedHashMap<>();
        Map<String, Object> reply = new LinkedHashMap<>();
        while (true) {
            String line;
            try {
                if (!lines.hasNext()) {
                    break;
                }
                line = lines.next();
            } catch (UncheckedIOException e) {
                log.warn("Gemini stream broke off: {}", forLog(e.toString()));
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN, e);
            }
            if (!line.startsWith("data:")) {
                continue;
            }
            JsonNode chunk = parse(line.substring(5));
            if (!chunk.isObject() || chunk.has("error")) {
                log.warn("Gemini stream failed: {}", forLog(chunk.path("error").path("message").asString("unreadable")));
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "The AI service sent an unreadable reply; try again.");
            }
            for (String field : List.of("promptFeedback", "usageMetadata")) {
                if (chunk.has(field)) {
                    reply.put(field, chunk.path(field));
                }
            }
            JsonNode first = chunk.path("candidates").path(0);
            if (first.has("finishReason")) {
                candidate.put("finishReason", first.path("finishReason").asString(""));
            }
            for (JsonNode part : first.path("content").path("parts")) {
                parts.add(part);
                if (part.has("text") && !part.path("thought").asBoolean(false)) {
                    onText.accept(part.path("text").asString(""));
                }
            }
        }
        candidate.put("content", Map.of("role", "model", "parts", parts));
        reply.put("candidates", List.of(candidate));
        return JSON.valueToTree(reply);
    }

    /**
     * ============================================================================
     * @function: logCall
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Counts and times only: never the prompt or the answer.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows where chat time goes.
     * ============================================================================
     */
    private void logCall(int status, long started, int attempt, int tools, JsonNode reply) {
        JsonNode usage = reply.path("usageMetadata");
        log.info("Gemini call: model={} http={} ms={} attempt={} tools={} promptTokens={} thoughtTokens={} "
                        + "outputTokens={}", model, status, (System.nanoTime() - started) / 1_000_000, attempt + 1,
                tools, usage.path("promptTokenCount").asInt(0), usage.path("thoughtsTokenCount").asInt(0),
                usage.path("candidatesTokenCount").asInt(0));
    }

    /**
     * ============================================================================
     * @function: declaration
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Converts an MCP tool to a Gemini function declaration, passing its JSON Schema through.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells the AI what it can look up.
     * ============================================================================
     */
    private static Map<String, Object> declaration(BiltConnector.McpTool tool) {
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("name", tool.name());
        declaration.put("description", tool.description());
        if (tool.inputSchema() != null && !tool.inputSchema().isEmpty()) {
            declaration.put("parametersJsonSchema", tool.inputSchema());
        }
        return declaration;
    }

    /**
     * ============================================================================
     * @function: parse
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Response body to JSON; a missing node if it is not JSON. The parser's exception is
     *   discarded because it quotes the body.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A garbled AI reply becomes a clear error instead of a crash.
     * ============================================================================
     */
    private static JsonNode parse(String body) {
        try {
            return JSON.readTree(body);
        } catch (JacksonException e) {
            return JSON.missingNode();
        }
    }

    /**
     * ============================================================================
     * @function: failure
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Non-200 status and Google's error object to the client error: 401, 403 or
     *   400 API_KEY_INVALID and 404 are 503 naming the setting; daily quota and other 429 are
     *   429; 5xx is 503; anything else is 502. None of Google's text is passed through.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says what actually went wrong and what to do about it.
     * ============================================================================
     */
    private static ResponseStatusException failure(int status, JsonNode error) {
        if (status == 401 || status == 403 || status == 400 && isInvalidKey(error)) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, BAD_KEY);
        }
        if (status == 404) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI model was not found. Check GEMINI_MODEL.");
        }
        if (status == 429) {
            return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, isDailyQuota(error)
                    ? "Today's AI quota is used up. Try again " + retryTime(error) + "."
                    : "The AI service is busy; retry shortly.");
        }
        if (status >= 500) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DOWN);
        }
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The AI service rejected the request.");
    }

    /**
     * ============================================================================
     * @function: isInvalidKey
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if an error detail has reason API_KEY_INVALID.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells a wrong key apart from a bad request.
     * ============================================================================
     */
    private static boolean isInvalidKey(JsonNode error) {
        for (JsonNode detail : error.path("details")) {
            if (detail.path("reason").asString("").equals("API_KEY_INVALID")) {
                return true;
            }
        }
        return false;
    }

    /**
     * ============================================================================
     * @function: isDailyQuota
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if a quota violation's quotaId contains "PerDay".
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells a spent daily allowance apart from a brief rush.
     * ============================================================================
     */
    private static boolean isDailyQuota(JsonNode error) {
        for (JsonNode detail : error.path("details")) {
            for (JsonNode violation : detail.path("violations")) {
                if (violation.path("quotaId").asString("").contains("PerDay")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * ============================================================================
     * @function: retryTime
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   RetryInfo retryDelay ("50776s") as "in about N hours" (nearest) or "in about N minutes"
     *   (rounded up); "tomorrow" if there is none.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Roughly when the member can try again.
     * ============================================================================
     */
    private static String retryTime(JsonNode error) {
        for (JsonNode detail : error.path("details")) {
            String delay = detail.path("retryDelay").asString("");
            if (delay.matches("\\d+(\\.\\d+)?s")) {
                double seconds = Double.parseDouble(delay.substring(0, delay.length() - 1));
                boolean hours = seconds >= 3600;
                long amount = hours ? Math.round(seconds / 3600) : Math.max(1, (long) Math.ceil(seconds / 60));
                return "in about " + amount + (hours ? " hour" : " minute") + (amount == 1 ? "" : "s");
            }
        }
        return "tomorrow";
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
        String safe = text.replace(apiKey.strip(), "[redacted]").replaceAll("\\s+", " ");
        return safe.length() <= MAX_LOGGED_CHARS ? safe : safe.substring(0, MAX_LOGGED_CHARS);
    }
}
