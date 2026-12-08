package net.openan.a2at.sdk.llm.providers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.okhttp.OkHttpClient;
import com.openai.core.ClientOptions;
import com.openai.core.JsonNumber;
import com.openai.core.JsonValue;
import com.openai.core.ObjectMappers;
import com.openai.errors.OpenAIIoException;
import com.openai.models.ReasoningEffort;
import com.openai.models.ResponseFormatJsonObject;
import com.openai.models.ResponseFormatJsonSchema;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessageParam;
import com.openai.models.chat.completions.ChatCompletionSystemMessageParam;
import com.openai.models.chat.completions.ChatCompletionUserMessageParam;
import com.openai.models.completions.CompletionUsage;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import net.openan.a2at.sdk.llm.LLMClient;
import net.openan.a2at.sdk.llm.LLMClientConfig;
import net.openan.a2at.sdk.llm.LLMConfigError;
import net.openan.a2at.sdk.llm.LLMResponse;
import net.openan.a2at.sdk.llm.LLMRuntimeError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OpenAI LLM provider client.
 *
 * @since 2026-06
 */
public class OpenAIClient implements LLMClient {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final ObjectMapper PROVIDER_OBJECT_MAPPER = ObjectMappers.jsonMapper();

    private static final Logger log = LoggerFactory.getLogger(OpenAIClient.class);

    /**
     * Dedicated logger for structured {@code llm_call} request/response logging (DEBUG level). Separate from the module
     * logger so embedding applications can filter LLM call logs independently, e.g.
     * {@code logging.level.net.openan.a2at.sdk.llm.call=DEBUG}.
     */
    private static final Logger CALL_LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.llm.call");

    public static final String STRUCTURED_OUTPUT_SCHEMA_NAME = "structured_output";

    private static final Consumer<Map<String, Object>> NO_REQUEST_OBSERVER = request -> {};

    private static final Consumer<Map<String, Object>> NO_WIRE_REQUEST_OBSERVER = request -> {};

    private final LLMClientConfig config;

    private final BiFunction<LLMClientConfig, ChatCompletionCreateParams, ChatCompletion> executor;

    private volatile Consumer<Map<String, Object>> requestObserver = NO_REQUEST_OBSERVER;

    private volatile Consumer<Map<String, Object>> wireRequestObserver = NO_WIRE_REQUEST_OBSERVER;

    @SuppressWarnings("deprecation")
    private com.openai.client.OpenAIClient sdkClient;

    public OpenAIClient(LLMClientConfig config) {
        this(config, null);
    }

    OpenAIClient(
            LLMClientConfig config, BiFunction<LLMClientConfig, ChatCompletionCreateParams, ChatCompletion> executor) {
        if (config.apiKey() == null || config.apiKey().isBlank()) {
            throw new LLMConfigError(config.provider() + " client requires a non-empty api_key");
        }
        this.config = config;
        this.executor = executor == null ? this::executeWithSdk : executor;
    }

    @Override
    public String provider() {
        return config.provider();
    }

    /**
     * Observes the JSON SDK parameters immediately before invocation. A null observer disables observation. This hook
     * does not observe transport retries or other requests created below the SDK method layer.
     */
    public void setRequestObserver(Consumer<Map<String, Object>> requestObserver) {
        this.requestObserver = requestObserver == null ? NO_REQUEST_OBSERVER : requestObserver;
    }

    /**
     * Observes each actual JSON HTTP request body submitted to the provider transport, including retries. A null
     * observer disables observation. Observation failures never prevent the provider request.
     */
    public void setWireRequestObserver(Consumer<Map<String, Object>> wireRequestObserver) {
        this.wireRequestObserver = wireRequestObserver == null ? NO_WIRE_REQUEST_OBSERVER : wireRequestObserver;
    }

    @Override
    public LLMResponse structured(
            List<Map<String, String>> messages, Map<String, Object> jsonSchema, Double temperature, Integer maxTokens) {
        if (config.baseUrl() == null || config.baseUrl().isBlank()) {
            throw new LLMConfigError(config.provider() + " client requires a non-empty base_url");
        }
        ChatCompletionCreateParams params = buildStructuredParams(messages, jsonSchema, temperature, maxTokens);
        notifyRequestObserver(params);
        long startNanos = System.nanoTime();
        boolean debugEnabled = CALL_LOG.isDebugEnabled();
        if (debugEnabled) {
            logRequest(
                    messages,
                    params.messages().size(),
                    temperature == null ? config.temperature() : temperature,
                    maxTokens == null ? config.maxTokens() : maxTokens);
        }
        try {
            ChatCompletion response = null;
            int attempts = config.timeoutRetries() + 1;
            for (int attempt = 1; ; attempt++) {
                try {
                    response = executor.apply(config, params);
                    break;
                } catch (LLMConfigError error) {
                    throw error;
                } catch (Exception error) {
                    if (!isTransportTimeout(error)) {
                        throw error;
                    }
                    if (attempt >= attempts) {
                        throw new LLMRuntimeError(
                                config.provider() + " invocation timed out after " + attempts + " attempt(s): "
                                        + error.getMessage(),
                                error);
                    }
                    log.warn("{} invocation timed out (attempt {}/{}); retrying", config.provider(), attempt, attempts);
                }
            }
            LLMResponse parsed = parseResponse(response);
            if (debugEnabled) {
                logResponse(startNanos, response);
            }
            return parsed;
        } catch (LLMConfigError | LLMRuntimeError error) {
            if (debugEnabled) {
                logError(startNanos, error);
            }
            throw error;
        } catch (Exception error) {
            if (debugEnabled) {
                logError(startNanos, error);
            }
            throw new LLMRuntimeError(config.provider() + " invocation failed: " + error.getMessage(), error);
        }
    }

    private static boolean isTransportTimeout(Throwable error) {
        if (!(error instanceof OpenAIIoException)) {
            return false;
        }
        Throwable current = error.getCause();
        while (current != null) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException
                    || current instanceof TimeoutException) {
                return true;
            }
            if (current.getCause() == current) {
                return false;
            }
            current = current.getCause();
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private ChatCompletionCreateParams buildStructuredParams(
            List<Map<String, String>> messages, Map<String, Object> jsonSchema, Double temperature, Integer maxTokens) {
        ChatCompletionCreateParams.Builder builder =
                ChatCompletionCreateParams.builder().model(config.model()).messages(mapMessages(messages));
        if (LLMClientConfig.DEFAULT_RESPONSE_FORMAT.equals(config.responseFormat())) {
            builder.jsonSchemaResponseFormat(jsonSchemaResponse(jsonSchema));
        } else {
            builder.responseFormat(ResponseFormatJsonObject.builder().build());
        }
        Double resolvedTemperature = temperature == null ? config.temperature() : temperature;
        Integer resolvedMaxTokens = maxTokens == null ? config.maxTokens() : maxTokens;
        if (resolvedTemperature != null) {
            builder.temperature(resolvedTemperature);
        }
        if (resolvedMaxTokens != null) {
            builder.maxTokens(resolvedMaxTokens);
        }
        if (config.reasoningEffort() != null && !config.reasoningEffort().isBlank()) {
            builder.reasoningEffort(ReasoningEffort.of(config.reasoningEffort()));
        }
        if (config.extraBody() != null && !config.extraBody().isEmpty()) {
            config.extraBody().forEach((key, value) -> builder.putAdditionalBodyProperty(key, JsonValue.from(value)));
        }
        return builder.build();
    }

    private List<ChatCompletionMessageParam> mapMessages(List<Map<String, String>> messages) {
        List<ChatCompletionMessageParam> mappedMessages = new ArrayList<>(messages.size());
        for (Map<String, String> message : messages) {
            mappedMessages.add(mapMessage(message));
        }
        return mappedMessages;
    }

    private static ResponseFormatJsonSchema.JsonSchema jsonSchemaResponse(Map<String, Object> jsonSchema) {
        ResponseFormatJsonSchema.JsonSchema.Schema.Builder schema =
                ResponseFormatJsonSchema.JsonSchema.Schema.builder();
        if (jsonSchema != null) {
            jsonSchema.forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
        }
        return ResponseFormatJsonSchema.JsonSchema.builder()
                .name(STRUCTURED_OUTPUT_SCHEMA_NAME)
                .schema(schema.build())
                .build();
    }

    private static ChatCompletionMessageParam mapMessage(Map<String, String> message) {
        String role = message.getOrDefault("role", "").toLowerCase(Locale.ROOT);
        String content = message.getOrDefault("content", "");
        if ("system".equals(role)) {
            return systemMessage(content);
        }
        return ChatCompletionMessageParam.ofUser(
                ChatCompletionUserMessageParam.builder().content(content).build());
    }

    private static ChatCompletionMessageParam systemMessage(String content) {
        return ChatCompletionMessageParam.ofSystem(
                ChatCompletionSystemMessageParam.builder().content(content).build());
    }

    private static String toJson(Object value) {
        try {
            return OBJECT_MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new LLMRuntimeError("Failed to serialize JSON schema", error);
        }
    }

    private LLMResponse parseResponse(ChatCompletion response) {
        return new LLMResponse(
                extractJsonObjectString(response), response.model(), mapUsage(response), mapMetadata(response));
    }

    private String extractJsonObjectString(ChatCompletion response) {
        String rawContent = extractMessageText(response);
        if (rawContent == null || rawContent.isBlank()) {
            throw new LLMRuntimeError(config.provider()
                    + " returned empty content (finish_reason=" + extractFinishReason(response)
                    + "): typically rate limiting, a request timeout, or max_tokens exhausted by reasoning"
                    + " content - check model quotas and the MAX_TOKENS/TIMEOUT settings");
        }
        String candidate = extractJsonObject(rawContent);
        if (candidate == null) {
            throw new LLMRuntimeError(config.provider() + " returned invalid json: no JSON object found in response");
        }
        try {
            Object parsed = OBJECT_MAPPER
                    .reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(candidate, Object.class);
            if (!(parsed instanceof Map<?, ?>)) {
                throw new LLMRuntimeError(config.provider() + " must return a JSON object string");
            }
            return candidate;
        } catch (LLMRuntimeError error) {
            throw error;
        } catch (IOException error) {
            throw new LLMRuntimeError(config.provider() + " returned invalid json: " + error.getMessage(), error);
        }
    }

    /**
     * Extracts a JSON object from an OpenAI-compatible response that may contain Markdown fences or surrounding prose.
     * Braces inside JSON strings do not affect the object depth.
     */
    private static String extractJsonObject(String content) {
        String text = content.strip();
        if (text.startsWith("```")) {
            int newline = text.indexOf('\n');
            if (newline >= 0) {
                text = text.substring(newline + 1);
            }
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            text = text.strip();
        }
        if (isValidJson(text)) {
            return text;
        }

        int start = text.indexOf('{');
        while (start >= 0) {
            int depth = 0;
            boolean inString = false;
            boolean escaped = false;
            int searchFrom = text.length();
            for (int index = start; index < text.length(); index++) {
                char current = text.charAt(index);
                if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (current == '\\') {
                        escaped = true;
                    } else if (current == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (current == '"') {
                    inString = true;
                } else if (current == '{') {
                    depth++;
                } else if (current == '}') {
                    depth--;
                    if (depth == 0) {
                        String candidate = text.substring(start, index + 1);
                        if (isValidJson(candidate)) {
                            return candidate;
                        }
                        searchFrom = index + 1;
                        break;
                    }
                }
            }
            start = text.indexOf('{', searchFrom);
        }
        return null;
    }

    private static boolean isValidJson(String text) {
        if (text.isEmpty()) {
            return false;
        }
        try {
            OBJECT_MAPPER
                    .reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(text, Object.class);
            return true;
        } catch (IOException error) {
            return false;
        }
    }

    private static String extractFinishReason(ChatCompletion response) {
        if (response.choices().isEmpty()) {
            return "unknown";
        }
        Object finishReason = response.choices().get(0).finishReason();
        return finishReason == null ? "none" : finishReason.toString();
    }

    private String extractMessageText(ChatCompletion response) {
        if (response.choices().isEmpty()) {
            throw new LLMRuntimeError(config.provider() + " response did not include any choices");
        }
        return response.choices()
                .get(0)
                .message()
                .content()
                .orElseThrow(() -> new LLMRuntimeError(config.provider()
                        + " response did not include message content (finish_reason="
                        + extractFinishReason(response) + ")"));
    }

    private static Map<String, Integer> mapUsage(ChatCompletion response) {
        Map<String, Integer> usage = new LinkedHashMap<>();
        if (response.usage().isEmpty()) {
            return usage;
        }
        CompletionUsage providerUsage = response.usage().orElseThrow();
        int promptTokens = Math.toIntExact(providerUsage.promptTokens());
        int completionTokens = Math.toIntExact(providerUsage.completionTokens());
        int totalTokens = Math.toIntExact(providerUsage.totalTokens());
        usage.put("prompt_tokens", promptTokens);
        usage.put("completion_tokens", completionTokens);
        usage.put("total_tokens", totalTokens == 0 ? promptTokens + completionTokens : totalTokens);
        Integer cached = cachedTokens(providerUsage);
        if (cached != null) {
            usage.put("cached", cached);
        }
        return usage;
    }

    private static Integer cachedTokens(CompletionUsage providerUsage) {
        Long openAiCached = providerUsage
                .promptTokensDetails()
                .flatMap(CompletionUsage.PromptTokensDetails::cachedTokens)
                .orElse(null);
        if (openAiCached != null && openAiCached >= Integer.MIN_VALUE && openAiCached <= Integer.MAX_VALUE) {
            return openAiCached.intValue();
        }
        JsonValue cacheHits = providerUsage._additionalProperties().get("prompt_cache_hit_tokens");
        if (cacheHits instanceof JsonNumber number) {
            return integralInt(number.value());
        }
        return null;
    }

    private static Integer integralInt(Number value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            return value.intValue();
        }
        if (value instanceof Long longValue && longValue >= Integer.MIN_VALUE && longValue <= Integer.MAX_VALUE) {
            return longValue.intValue();
        }
        if (value instanceof BigInteger bigInteger
                && bigInteger.compareTo(BigInteger.valueOf(Integer.MIN_VALUE)) >= 0
                && bigInteger.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) <= 0) {
            return bigInteger.intValue();
        }
        return null;
    }

    private static Map<String, Object> mapMetadata(ChatCompletion response) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("responseId", response.id());
        return metadata;
    }

    private void notifyRequestObserver(ChatCompletionCreateParams params) {
        Consumer<Map<String, Object>> observer = requestObserver;
        if (observer == NO_REQUEST_OBSERVER) {
            return;
        }
        try {
            Map<String, Object> body = PROVIDER_OBJECT_MAPPER.readValue(
                    PROVIDER_OBJECT_MAPPER.writeValueAsString(params._body()), new TypeReference<>() {});
            observer.accept(body);
        } catch (JsonProcessingException error) {
            throw new LLMRuntimeError("Failed to serialize the OpenAI request body", error);
        }
    }

    private void notifyWireRequestObserver(Map<String, Object> request) {
        Consumer<Map<String, Object>> observer = wireRequestObserver;
        if (observer != NO_WIRE_REQUEST_OBSERVER) {
            observer.accept(request);
        }
    }

    private void logRequest(
            List<Map<String, String>> messages,
            int messageCount,
            Double resolvedTemperature,
            Integer resolvedMaxTokens) {
        String messagesJson = toJson(messages);
        CALL_LOG.debug(
                "llm_call event=request ts={} provider={} model={} messages={} chars={} temperature={} max_tokens={}",
                utcNow(),
                config.provider(),
                config.model(),
                messageCount,
                messagesJson.length(),
                resolvedTemperature == null ? "-" : resolvedTemperature,
                resolvedMaxTokens == null ? "-" : resolvedMaxTokens);
        if (config.detailLogEnabled()) {
            CALL_LOG.debug(
                    "llm_call event=request_body ts={} provider={} model={} messages_json={}",
                    utcNow(),
                    config.provider(),
                    config.model(),
                    messagesJson);
        }
    }

    private void logResponse(long startNanos, ChatCompletion response) {
        String contentText = extractMessageText(response);
        Map<String, Integer> usage = mapUsage(response);
        CALL_LOG.debug(
                "llm_call event=response ts={} provider={} model={} elapsed_ms={} prompt_tokens={} completion_tokens={} total_tokens={} content_chars={} response_id={}",
                utcNow(),
                config.provider(),
                response.model(),
                elapsedMs(startNanos),
                usage.get("prompt_tokens"),
                usage.get("completion_tokens"),
                usage.get("total_tokens"),
                contentText.length(),
                response.id());
        if (config.detailLogEnabled()) {
            CALL_LOG.debug(
                    "llm_call event=response_body ts={} provider={} model={} content={}",
                    utcNow(),
                    config.provider(),
                    response.model(),
                    contentText);
        }
    }

    private void logError(long startNanos, Throwable error) {
        CALL_LOG.debug(
                "llm_call event=error ts={} provider={} model={} elapsed_ms={} error_code={} error={}",
                utcNow(),
                config.provider(),
                config.model(),
                elapsedMs(startNanos),
                error.getClass().getSimpleName(),
                error.getMessage());
    }

    private static String elapsedMs(long startNanos) {
        return String.format(Locale.ROOT, "%.1f", (System.nanoTime() - startNanos) / 1_000_000.0d);
    }

    private static String utcNow() {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    @SuppressWarnings("deprecation")
    private ChatCompletion executeWithSdk(LLMClientConfig runtimeConfig, ChatCompletionCreateParams params) {
        return sdkClient(runtimeConfig).chat().completions().create(params);
    }

    @SuppressWarnings("deprecation")
    private synchronized com.openai.client.OpenAIClient sdkClient(LLMClientConfig runtimeConfig) {
        if (sdkClient == null) {
            OkHttpClient.Builder transportBuilder = OkHttpClient.builder();
            if (runtimeConfig.disableSystemProxy()) {
                transportBuilder.proxy(Proxy.NO_PROXY);
            }
            if (!runtimeConfig.sslVerify()) {
                applyInsecureTls(transportBuilder);
            }
            Duration timeout = runtimeConfig.timeoutSeconds() != null && runtimeConfig.timeoutSeconds() > 0.0d
                    ? Duration.ofMillis(Math.max(1L, Math.round(runtimeConfig.timeoutSeconds() * 1000.0d)))
                    : null;
            if (timeout != null) {
                transportBuilder.timeout(timeout);
            }
            ClientOptions.Builder clientOptions = ClientOptions.builder()
                    .httpClient(new ObservingHttpClient(transportBuilder.build(), this::notifyWireRequestObserver))
                    .apiKey(runtimeConfig.apiKey())
                    .baseUrl(runtimeConfig.baseUrl());
            if (timeout != null) {
                clientOptions.timeout(timeout);
            }
            sdkClient = new com.openai.client.OpenAIClientImpl(clientOptions.build());
        }
        return sdkClient;
    }

    /**
     * Disables TLS certificate-chain and hostname verification for the provider endpoint.
     *
     * <p>Only for controlled environments whose HTTPS endpoint cannot yet present a certificate trusted by the JVM.
     * Everything else on the connection keeps the OpenAI SDK defaults.
     */
    private static void applyInsecureTls(OkHttpClient.Builder builder) {
        X509TrustManager trustAllManager = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[] {trustAllManager}, new SecureRandom());
            builder.sslSocketFactory(sslContext.getSocketFactory());
        } catch (Exception error) {
            throw new LLMConfigError("Failed to disable TLS certificate-chain and hostname verification", error);
        }
        builder.trustManager(trustAllManager);
        builder.hostnameVerifier((hostname, session) -> true);
        log.warn("[A2AT-LLM] TLS certificate chain and hostname verification are disabled; "
                + "use only in controlled environments with trusted networks");
    }
}
