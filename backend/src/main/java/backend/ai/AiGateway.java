package backend.ai;

import java.util.List;
import java.util.Map;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.MessageCreateParams;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import backend.mcp.BiltConnector;

/**
 * ============================================================================
 * @file: AiGateway
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Single point of contact with the Claude Messages API (official SDK, claude-opus-5-5,
 *   server-side refusal fallback). The API key stays server-side.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Connects the concierge to its AI model.
 * ============================================================================
 */
@Component
public class AiGateway {

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private AnthropicClient client;

    /**
     * ============================================================================
     * @function: AiGateway
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Settings only; the client is built on first use so the app starts without credentials.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public AiGateway(@Value("${anthropic.api-key:}") String apiKey,
                     @Value("${anthropic.base-url:}") String baseUrl,
                     @Value("${anthropic.model}") String model) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
    }

    /**
     * ============================================================================
     * @function: complete
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One non-streaming request with the given history and tools. SDK retries 429/5xx.
     *   API failures become 429, or 503 with no upstream details.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks the AI for the next step of the conversation.
     * ============================================================================
     */
    public BetaMessage complete(String system, List<BetaMessageParam> history, List<BiltConnector.McpTool> tools) {
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(16000L)
                .system(system)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .messages(history);
        tools.forEach(tool -> params.addTool(toTool(tool)));
        try {
            return client().beta().messages().create(params.build());
        } catch (RateLimitException e) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "The AI service is busy; retry shortly.", e);
        } catch (AnthropicException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI service is unavailable. Check ANTHROPIC_API_KEY.", e);
        }
    }

    /**
     * ============================================================================
     * @function: client
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Lazy client: environment or `ant auth login` credentials, overridden by the configured key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Signs in to the AI service.
     * ============================================================================
     */
    private synchronized AnthropicClient client() {
        if (client == null) {
            AnthropicOkHttpClient.Builder builder = AnthropicOkHttpClient.builder().fromEnv();
            if (!apiKey.isBlank()) {
                builder.apiKey(apiKey);
            }
            if (!baseUrl.isBlank()) {
                builder.baseUrl(baseUrl);
            }
            client = builder.build();
        }
        return client;
    }

    /**
     * ============================================================================
     * @function: toTool
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Converts an MCP tool and its JSON schema to a Messages API tool definition.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells the AI what it can look up.
     * ============================================================================
     */
    private static BetaTool toTool(BiltConnector.McpTool tool) {
        BetaTool.InputSchema.Builder schema = BetaTool.InputSchema.builder();
        Map<String, Object> source = tool.inputSchema() == null ? Map.of() : tool.inputSchema();
        source.forEach((key, value) -> {
            if (!"type".equals(key)) {
                schema.putAdditionalProperty(key, JsonValue.from(value));
            }
        });
        return BetaTool.builder()
                .name(tool.name())
                .description(tool.description())
                .inputSchema(schema.build())
                .build();
    }
}
