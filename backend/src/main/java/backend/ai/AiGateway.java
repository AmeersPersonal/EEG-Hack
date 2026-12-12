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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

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
 *   only in the x-goog-api-key header.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Connects the concierge to Google Gemini.
 * ============================================================================
 */
@Component
public class AiGateway {

    private static final JsonMapper JSON = JsonMapper.builder().build();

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
     *   One non-streaming generateContent call with store=false. Retries 429/502/503/504 twice.
     *   Returns the response body. Failures become 429, or 503 with no upstream details.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks the AI for the next step of the conversation.
     * ============================================================================
     */
    public JsonNode complete(String system, List<JsonNode> history, List<BiltConnector.McpTool> tools) {
        if (apiKey.isBlank()) {
            throw unavailable(null);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system))));
        body.put("contents", history);
        if (!tools.isEmpty()) {
            body.put("tools", List.of(Map.of("functionDeclarations", tools.stream().map(AiGateway::declaration).toList())));
        }
        body.put("generationConfig", Map.of("maxOutputTokens", 16000));
        body.put("store", false);
        HttpRequest request = HttpRequest.newBuilder(url)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .timeout(Duration.ofSeconds(120))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
        try {
            for (int attempt = 0; ; attempt++) {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    return JSON.readTree(response.body());
                }
                if ((status == 429 || status >= 502 && status <= 504) && attempt < 2) {
                    Thread.sleep(1000L << attempt);
                    continue;
                }
                if (status == 429) {
                    throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                            "The AI service is busy; retry shortly.");
                }
                throw unavailable(null);
            }
        } catch (IOException e) {
            throw unavailable(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(e);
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
     * @function: unavailable
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds the 503 error without upstream details.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says the AI cannot be reached.
     * ============================================================================
     */
    private static ResponseStatusException unavailable(Throwable cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "The AI service is unavailable. Check GEMINI_API_KEY.", cause);
    }
}
