package backend.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * @file: AiGateway
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Single point of contact with the Google Gemini API (REST generateContent). Messages are raw
 *   JSON so thought signatures are replayed exactly. The API key stays server-side and is sent
 *   only in the x-goog-api-key header. Failures are logged at WARN without the key or the
 *   request, and mapped to fixed client messages that carry none of Google's text.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Connects the concierge to Google Gemini and says plainly why when it cannot answer.
 * ============================================================================
 */
@Component
public class AiGateway {

    private static final Logger log = LoggerFactory.getLogger(AiGateway.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_LOGGED_CHARS = 300;
    private static final String BAD_KEY = "The AI service did not accept the API key. Check GEMINI_API_KEY.";
    private static final String DOWN = "The AI service is temporarily unavailable; try again.";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String apiKey;
    private final URI url;

    /**
     * ============================================================================
     * @function: AiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds the model URL. The app starts without a key; requests then fail with 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public AiGateway(@Value("${gemini.api-key:}") String apiKey,
                     @Value("${gemini.base-url}") String baseUrl,
                     @Value("${gemini.model}") String model) {
        this.apiKey = apiKey;
        this.url = URI.create(baseUrl + "/v1beta/models/" + model + ":generateContent");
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
        if (apiKey.isBlank()) {
            log.warn("Gemini not called: GEMINI_API_KEY is not set");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI service is not set up: GEMINI_API_KEY is not set.");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system))));
        body.put("contents", history);
        if (!tools.isEmpty()) {
            body.put("tools", List.of(Map.of("functionDeclarations", tools.stream().map(AiGateway::declaration).toList())));
        }
        body.put("generationConfig", Map.of("maxOutputTokens", 16000));
        body.put("store", false);
        HttpRequest.Builder builder = HttpRequest.newBuilder(url)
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
        HttpRequest request = builder.build();
        try {
            for (int attempt = 0; ; attempt++) {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                JsonNode reply = parse(response.body());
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
