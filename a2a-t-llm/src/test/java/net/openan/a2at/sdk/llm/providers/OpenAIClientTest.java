package net.openan.a2at.sdk.llm.providers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.node.TextNode;
import com.openai.core.JsonValue;
import com.openai.errors.OpenAIIoException;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.completions.CompletionUsage;
import java.io.IOException;
import java.math.BigInteger;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.llm.LLMClientConfig;
import net.openan.a2at.sdk.llm.LLMConfigError;
import net.openan.a2at.sdk.llm.LLMResponse;
import net.openan.a2at.sdk.llm.LLMRuntimeError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class OpenAIClientTest {

    private final ListAppender<ILoggingEvent> callLogAppender = new ListAppender<>();

    private final Logger callLogger = (Logger) LoggerFactory.getLogger("net.openan.a2at.sdk.llm.call");

    @BeforeEach
    void attachCallLogAppender() {
        callLogAppender.start();
        callLogger.addAppender(callLogAppender);
    }

    @AfterEach
    void detachCallLogAppender() {
        callLogger.detachAppender(callLogAppender);
        callLogger.setLevel(null);
    }

    @Test
    void rejectsBlankApiKeyOnConstruction() {
        LLMConfigError error = assertThrows(
                LLMConfigError.class, () -> new OpenAIClient(config("   ", "https://api.example.test/v1")));

        assertTrue(error.getMessage().contains("api_key"));
    }

    @Test
    void allowsMissingBaseUrlUntilStructuredInvocation() {
        OpenAIClient client = new OpenAIClient(config("sk-test", null), (runtimeConfig, requestParams) -> {
            throw new AssertionError("executor should not run without baseUrl");
        });

        LLMConfigError error = assertThrows(
                LLMConfigError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        assertTrue(error.getMessage().contains("base_url"));
    }

    @Test
    void structuredBuildsJsonSchemaPayloadAndPassesMessagesThrough() {
        AtomicReference<ChatCompletionCreateParams> capturedParams = new AtomicReference<>();
        OpenAIClient client =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    capturedParams.set(requestParams);
                    return chatCompletion("{\"device_type\":\"router\"}");
                });

        LLMResponse response = client.structured(
                List.of(Map.of("role", "user", "content", "extract router")),
                Map.of(
                        "type", "object",
                        "properties", Map.of("device_type", Map.of("type", "string")),
                        "required", List.of("device_type")),
                0.25d,
                9);

        assertEquals("{\"device_type\":\"router\"}", response.content());
        assertEquals("gpt-4o-mini", response.model());
        assertEquals(7, response.usage().get("prompt_tokens"));
        assertEquals(2, response.usage().get("completion_tokens"));
        assertEquals(9, response.usage().get("total_tokens"));
        assertEquals("chatcmpl_123", response.metadata().get("responseId"));

        ChatCompletionCreateParams params = capturedParams.get();
        assertEquals("gpt-4o-mini", params.model().asString());
        assertEquals(0.25d, params.temperature().orElseThrow());
        assertEquals(9L, maxTokens(params).orElseThrow());
        assertTrue(params.responseFormat().orElseThrow().isJsonSchema());
        assertEquals(
                "json_schema",
                params.responseFormat().orElseThrow().asJsonSchema()._type().convert(String.class));
        assertEquals(
                "structured_output",
                params.responseFormat()
                        .orElseThrow()
                        .asJsonSchema()
                        .jsonSchema()
                        .name());
        assertEquals(
                "object",
                params.responseFormat()
                        .orElseThrow()
                        .asJsonSchema()
                        .jsonSchema()
                        .schema()
                        .orElseThrow()
                        ._additionalProperties()
                        .get("type")
                        .convert(String.class));
        assertEquals(1, params.messages().size());
        assertTrue(params.messages().get(0).isUser());
        assertEquals(
                "extract router", params.messages().get(0).asUser().content().asText());
    }

    @Test
    void structuredFallsBackToConfigTemperatureAndMaxTokens() {
        AtomicReference<ChatCompletionCreateParams> capturedParams = new AtomicReference<>();
        LLMClientConfig config = new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                "sk-test",
                "https://api.example.test/v1",
                10,
                128,
                0.4d,
                null,
                300,
                100,
                false,
                true,
                false,
                null);
        OpenAIClient client = new OpenAIClient(config, (runtimeConfig, requestParams) -> {
            capturedParams.set(requestParams);
            return chatCompletion("{}");
        });

        client.structured(List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(0.4d, capturedParams.get().temperature().orElseThrow());
        assertEquals(128L, maxTokens(capturedParams.get()).orElseThrow());
    }

    @Test
    void requestObserverReceivesSerializedProviderRequestBody() {
        AtomicReference<Map<String, Object>> observedRequest = new AtomicReference<>();
        OpenAIClient client =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    return chatCompletion("{}");
                });
        client.setRequestObserver(observedRequest::set);

        client.structured(List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), 0.2d, 9);

        assertEquals(
                Map.of(
                        "model",
                        "gpt-4o-mini",
                        "messages",
                        List.of(Map.of("role", "user", "content", "extract")),
                        "response_format",
                        Map.of(
                                "type",
                                "json_schema",
                                "json_schema",
                                Map.of("name", "structured_output", "schema", Map.of("type", "object"))),
                        "temperature",
                        0.2d,
                        "max_tokens",
                        9),
                observedRequest.get());
    }

    @Test
    void structuredOmitsTemperatureAndMaxTokensWhenUnset() {
        AtomicReference<ChatCompletionCreateParams> capturedParams = new AtomicReference<>();
        OpenAIClient client =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    capturedParams.set(requestParams);
                    return chatCompletion("{}");
                });

        client.structured(List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertTrue(capturedParams.get().temperature().isEmpty());
        assertTrue(!maxTokens(capturedParams.get()).isPresent());
    }

    @Test
    void wrapsProviderFailuresAsRuntimeErrors() {
        OpenAIClient client =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    throw new IllegalStateException("provider unavailable");
                });

        LLMRuntimeError error = assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        assertTrue(error.getMessage().contains("openai"));
        assertInstanceOf(IllegalStateException.class, error.getCause());
    }

    @Test
    void rejectsNonJsonObjectResponses() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1"),
                (runtimeConfig, requestParams) -> chatCompletion("[\"not-object\"]"));

        assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));
    }

    @Test
    void extractsJsonObjectFromMarkdownCodeFence() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1"),
                (runtimeConfig, requestParams) -> chatCompletion("```json\n{\"device_type\":\"router\"}\n```"));

        LLMResponse response = client.structured(
                List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals("{\"device_type\":\"router\"}", response.content());
    }

    @Test
    void extractsJsonObjectFromProseAndTracksNestedStrings() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1"),
                (runtimeConfig, requestParams) -> chatCompletion(
                        "Result follows:\n{\"device_type\":\"router\",\"note\":\"use } and \\\"quotes\\\"\","
                                + "\"nested\":{\"value\":1}}\nDone."));

        LLMResponse response = client.structured(
                List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(
                "{\"device_type\":\"router\",\"note\":\"use } and \\\"quotes\\\"\",\"nested\":{\"value\":1}}",
                response.content());
    }

    @Test
    void rejectsResponseWithoutJsonObject() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1"),
                (runtimeConfig, requestParams) -> chatCompletion("No structured result is available."));

        LLMRuntimeError error = assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        assertTrue(error.getMessage().contains("no JSON object found"));
    }

    @Test
    void exposesConfiguredProvider() {
        OpenAIClient client = new OpenAIClient(config("sk-test", "https://api.example.test/v1"));

        assertEquals("openai", client.provider());
    }

    @Test
    void retriesTransportTimeoutsOnlyWhenConfigured() {
        AtomicInteger invocations = new AtomicInteger();
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", null, "json_schema", 1),
                (runtimeConfig, requestParams) -> {
                    if (invocations.getAndIncrement() == 0) {
                        throw new OpenAIIoException("I/O error", new SocketTimeoutException("read timed out"));
                    }
                    return chatCompletion("{}");
                });

        LLMResponse response = client.structured(
                List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(7, response.usage().get("prompt_tokens"));
        assertEquals(2, invocations.get());
    }

    @Test
    void reportsExhaustedTimeoutAttempts() {
        AtomicInteger invocations = new AtomicInteger();
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", null, "json_schema", 2),
                (runtimeConfig, requestParams) -> {
                    invocations.incrementAndGet();
                    throw new OpenAIIoException("I/O error", new SocketTimeoutException("read timed out"));
                });

        LLMRuntimeError error = assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        assertTrue(error.getMessage().contains("timed out after 3 attempt(s)"));
        assertEquals(3, invocations.get());
    }

    @Test
    void doesNotRetryArbitraryExceptionsWithNestedTimeoutCauses() {
        AtomicInteger invocations = new AtomicInteger();
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", null, "json_schema", 2),
                (runtimeConfig, requestParams) -> {
                    invocations.incrementAndGet();
                    throw new IllegalStateException(new SocketTimeoutException("nested timeout"));
                });

        LLMRuntimeError error = assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        assertEquals(1, invocations.get());
        assertTrue(error.getMessage().contains("invocation failed"));
    }

    @Test
    void doesNotRetryOrdinaryProviderIoFailures() {
        AtomicInteger invocations = new AtomicInteger();
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", null, "json_schema", 2),
                (runtimeConfig, requestParams) -> {
                    invocations.incrementAndGet();
                    throw new OpenAIIoException("connection refused", new IOException("connection refused"));
                });

        assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));
        assertEquals(1, invocations.get());
    }

    @Test
    void doesNotRetryTimeoutsOrOtherFailuresByDefault() {
        AtomicInteger timeoutInvocations = new AtomicInteger();
        OpenAIClient timeoutClient =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    timeoutInvocations.incrementAndGet();
                    throw new OpenAIIoException("I/O error", new SocketTimeoutException("read timed out"));
                });

        assertThrows(
                LLMRuntimeError.class,
                () -> timeoutClient.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));
        assertEquals(1, timeoutInvocations.get());

        AtomicInteger failureInvocations = new AtomicInteger();
        OpenAIClient failingClient = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", null, "json_schema", 2),
                (runtimeConfig, requestParams) -> {
                    failureInvocations.incrementAndGet();
                    throw new IllegalArgumentException("bad request");
                });

        assertThrows(
                LLMRuntimeError.class,
                () -> failingClient.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));
        assertEquals(1, failureInvocations.get());
    }

    @Test
    void forwardsExtraBodyAndSupportsPortableJsonObjectMode() {
        AtomicReference<Map<String, Object>> observedRequest = new AtomicReference<>();
        Map<String, Object> extraBody = Map.of("chat_template_kwargs", Map.of("enable_thinking", false));
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", extraBody, "json_object", 0),
                (runtimeConfig, requestParams) -> chatCompletion("{}"));
        client.setRequestObserver(observedRequest::set);

        client.structured(List.of(Map.of("role", "user", "content", "validate")), Map.of("type", "object"), null, null);

        assertEquals(Map.of("type", "json_object"), observedRequest.get().get("response_format"));
        assertEquals(
                extraBody.get("chat_template_kwargs"), observedRequest.get().get("chat_template_kwargs"));
    }

    @Test
    void forwardsJsonNullExtraBodyValues() {
        AtomicReference<Map<String, Object>> observedRequest = new AtomicReference<>();
        Map<String, Object> extraBody = new LinkedHashMap<>();
        extraBody.put("nullable", null);
        extraBody.put("enabled", true);
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", extraBody, "json_schema", 0),
                (runtimeConfig, requestParams) -> chatCompletion("{}"));
        client.setRequestObserver(observedRequest::set);

        client.structured(List.of(Map.of("role", "user", "content", "validate")), Map.of("type", "object"), null, null);

        assertTrue(observedRequest.get().containsKey("nullable"));
        assertEquals(null, observedRequest.get().get("nullable"));
        assertEquals(true, observedRequest.get().get("enabled"));
    }

    @Test
    void reportsEmptyUsageWhenProviderOmitsIt() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1"),
                (runtimeConfig, requestParams) -> chatCompletion("{}", null));

        LLMResponse response = client.structured(
                List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertTrue(response.usage().isEmpty());
    }

    @Test
    void reportsOpenAiAndDeepSeekCachedTokenUsage() {
        CompletionUsage openAiUsage = CompletionUsage.builder()
                .promptTokens(793)
                .completionTokens(2)
                .totalTokens(795)
                .promptTokensDetails(CompletionUsage.PromptTokensDetails.builder()
                        .cachedTokens(768)
                        .build())
                .build();
        CompletionUsage deepSeekUsage = CompletionUsage.builder()
                .promptTokens(10)
                .completionTokens(1)
                .totalTokens(11)
                .putAdditionalProperty("prompt_cache_hit_tokens", JsonValue.from(8))
                .build();

        LLMResponse openAiResponse = new OpenAIClient(
                        config("sk-test", "https://api.example.test/v1"),
                        (runtimeConfig, requestParams) -> chatCompletion("{}", openAiUsage))
                .structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);
        LLMResponse deepSeekResponse = new OpenAIClient(
                        config("sk-test", "https://api.example.test/v1"),
                        (runtimeConfig, requestParams) -> chatCompletion("{}", deepSeekUsage))
                .structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(768, openAiResponse.usage().get("cached"));
        assertEquals(8, deepSeekResponse.usage().get("cached"));
    }

    @Test
    void omitsUnreportedCacheCountButPreservesAReportedMiss() {
        CompletionUsage cacheMiss = CompletionUsage.builder()
                .promptTokens(11)
                .completionTokens(2)
                .totalTokens(13)
                .promptTokensDetails(CompletionUsage.PromptTokensDetails.builder()
                        .cachedTokens(0)
                        .build())
                .putAdditionalProperty("prompt_cache_hit_tokens", JsonValue.from(8))
                .build();

        LLMResponse cacheMissResponse = new OpenAIClient(
                        config("sk-test", "https://api.example.test/v1"),
                        (runtimeConfig, requestParams) -> chatCompletion("{}", cacheMiss))
                .structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        LLMResponse noCacheResponse = new OpenAIClient(
                        config("sk-test", "https://api.example.test/v1"),
                        (runtimeConfig, requestParams) -> chatCompletion("{}"))
                .structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(0, cacheMissResponse.usage().get("cached"));
        assertFalse(noCacheResponse.usage().containsKey("cached"));
    }

    @Test
    void ignoresMalformedOrOverflowingDeepSeekCacheCounts() {
        List<Object> invalidValues = List.of(true, "8", 8.0d, new BigInteger("2147483648"));
        for (Object invalidValue : invalidValues) {
            CompletionUsage usage = CompletionUsage.builder()
                    .promptTokens(10)
                    .completionTokens(1)
                    .totalTokens(11)
                    .putAdditionalProperty("prompt_cache_hit_tokens", JsonValue.from(invalidValue))
                    .build();

            LLMResponse response = new OpenAIClient(
                            config("sk-test", "https://api.example.test/v1"),
                            (runtimeConfig, requestParams) -> chatCompletion("{}", usage))
                    .structured(
                            List.of(Map.of("role", "user", "content", "extract")),
                            Map.of("type", "object"),
                            null,
                            null);

            assertFalse(response.usage().containsKey("cached"), String.valueOf(invalidValue));
            assertEquals(11, response.usage().get("total_tokens"));
        }
    }

    @Test
    void fallsBackToDeepSeekCacheCountWhenOpenAiValueOverflows() {
        CompletionUsage usage = CompletionUsage.builder()
                .promptTokens(10)
                .completionTokens(1)
                .totalTokens(11)
                .promptTokensDetails(CompletionUsage.PromptTokensDetails.builder()
                        .cachedTokens((long) Integer.MAX_VALUE + 1)
                        .build())
                .putAdditionalProperty("prompt_cache_hit_tokens", JsonValue.from(8))
                .build();

        LLMResponse response = new OpenAIClient(
                        config("sk-test", "https://api.example.test/v1"),
                        (runtimeConfig, requestParams) -> chatCompletion("{}", usage))
                .structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertEquals(8, response.usage().get("cached"));
    }

    @Test
    void concurrentStructuredCallsAllSucceed() throws Exception {
        AtomicInteger invocations = new AtomicInteger();
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        OpenAIClient client =
                new OpenAIClient(config("sk-test", "https://api.example.test/v1"), (runtimeConfig, requestParams) -> {
                    if (invocations.getAndIncrement() == 0) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(error);
                        }
                    }
                    return chatCompletion("{}");
                });

        int threadCount = 8;
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threadCount; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        client.structured(
                                List.of(Map.of("role", "user", "content", "hi")), Map.of("type", "object"), null, null);
                    } catch (Throwable error) {
                        firstFailure.compareAndSet(null, error);
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (java.util.concurrent.Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(null, firstFailure.get());
        assertEquals(8, invocations.get());
    }

    private static LLMClientConfig config(String apiKey, String baseUrl) {
        return new LLMClientConfig(
                "openai", "gpt-4o-mini", apiKey, baseUrl, 10, null, null, null, 300, 100, false, true, false, null);
    }

    private static LLMClientConfig config(
            String apiKey, String baseUrl, Map<String, Object> extraBody, String responseFormat, int timeoutRetries) {
        return new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                apiKey,
                baseUrl,
                10,
                null,
                null,
                null,
                300,
                100,
                false,
                true,
                false,
                null,
                extraBody,
                responseFormat,
                timeoutRetries);
    }

    private static LLMClientConfig config(String apiKey, String baseUrl, boolean detailLogEnabled) {
        return new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                apiKey,
                baseUrl,
                10,
                null,
                null,
                null,
                300,
                100,
                false,
                true,
                detailLogEnabled,
                null);
    }

    // ---- Detailed call logging (dedicated logger net.openan.a2at.sdk.llm.call at DEBUG) ----

    @Test
    void summaryLogsRecordedAtDebugWithoutPayloadWhenDetailLogDisabled() {
        OpenAIClient client = new OpenAIClient(
                config("sk-secret-summary", "https://api.example.test/v1", false),
                (runtimeConfig, requestParams) -> chatCompletion("{\"device_type\":\"router\"}"));

        client.structured(
                List.of(Map.of("role", "user", "content", "extract router")), Map.of("type", "object"), 0.25d, 9);

        List<String> messages = recordedMessages();
        assertTrue(messages.stream().anyMatch(line -> line.startsWith("llm_call event=request ")));
        assertTrue(messages.stream().anyMatch(line -> line.startsWith("llm_call event=response ")));
        assertTrue(messages.stream().noneMatch(line -> line.contains("event=request_body")));
        assertTrue(messages.stream().noneMatch(line -> line.contains("event=response_body")));

        String requestLine = messages.stream()
                .filter(line -> line.startsWith("llm_call event=request "))
                .findFirst()
                .orElseThrow();
        assertContains(
                requestLine,
                "provider=openai",
                "model=gpt-4o-mini",
                "messages=1",
                "chars=",
                "temperature=0.25",
                "max_tokens=9");

        String responseLine = messages.stream()
                .filter(line -> line.startsWith("llm_call event=response "))
                .findFirst()
                .orElseThrow();
        assertContains(
                responseLine,
                "provider=openai",
                "model=gpt-4o-mini",
                "elapsed_ms=",
                "prompt_tokens=7",
                "completion_tokens=2",
                "total_tokens=9",
                "content_chars=",
                "response_id=chatcmpl_123");

        assertTrue(
                messages.stream().noneMatch(line -> line.contains("sk-secret-summary")),
                "logs must not leak the API key");
    }

    @Test
    void payloadLinesRecordedWithoutTruncationWhenDetailLogEnabled() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", true),
                (runtimeConfig, requestParams) -> chatCompletion("{\"device_type\":\"router\"}"));

        client.structured(
                List.of(Map.of("role", "user", "content", "extract the device type here please")),
                Map.of("type", "object", "properties", Map.of("device_type", Map.of("type", "string"))),
                null,
                null);

        List<String> messages = recordedMessages();
        String requestBodyLine = messages.stream()
                .filter(line -> line.contains("event=request_body"))
                .findFirst()
                .orElseThrow();
        assertContains(requestBodyLine, "extract the device type here please");
        assertTrue(!requestBodyLine.contains("Return a valid JSON object string"));
        String responseBodyLine = messages.stream()
                .filter(line -> line.contains("event=response_body"))
                .findFirst()
                .orElseThrow();
        assertContains(responseBodyLine, "{\"device_type\":\"router\"}");
    }

    @Test
    void errorLineRecordedOnProviderFailure() {
        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", false), (runtimeConfig, requestParams) -> {
                    throw new IllegalStateException("provider unavailable");
                });

        assertThrows(
                LLMRuntimeError.class,
                () -> client.structured(
                        List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null));

        List<String> messages = recordedMessages();
        String errorLine = messages.stream()
                .filter(line -> line.startsWith("llm_call event=error "))
                .findFirst()
                .orElseThrow();
        assertContains(errorLine, "elapsed_ms=", "error_code=IllegalStateException", "error=provider unavailable");
        assertTrue(!errorLine.contains("prompt_tokens"), "token fields must not appear on the error line");
        assertTrue(messages.stream().noneMatch(line -> line.contains("event=response")));
    }

    @Test
    void noCallLogsWhenDedicatedLoggerNotEnabledForDebug() {
        callLogger.setLevel(Level.INFO);

        OpenAIClient client = new OpenAIClient(
                config("sk-test", "https://api.example.test/v1", true), (runtimeConfig, requestParams) -> {
                    return chatCompletion("{}");
                });

        client.structured(List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        assertTrue(
                recordedMessages().isEmpty(),
                "no llm_call logs expected when the dedicated logger is not enabled for DEBUG");
    }

    private List<String> recordedMessages() {
        return callLogAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private static void assertContains(String message, String... fragments) {
        for (String fragment : fragments) {
            assertTrue(message.contains(fragment), "expected [" + message + "] to contain [" + fragment + "]");
        }
    }

    private static ChatCompletion chatCompletion(String content) {
        return chatCompletion(
                content,
                CompletionUsage.builder()
                        .promptTokens(7)
                        .completionTokens(2)
                        .totalTokens(9)
                        .build());
    }

    private static ChatCompletion chatCompletion(String content, CompletionUsage usage) {
        ChatCompletion.Builder builder = ChatCompletion.builder()
                .id("chatcmpl_123")
                .addChoice(ChatCompletion.Choice.builder()
                        .finishReason(ChatCompletion.Choice.FinishReason.STOP)
                        .index(0)
                        .logprobs(Optional.empty())
                        .message(ChatCompletionMessage.builder()
                                .role(jsonString("assistant"))
                                .content(content)
                                .refusal(Optional.empty())
                                .build())
                        .build())
                .created(1L)
                .model("gpt-4o-mini")
                .object_(jsonString("chat.completion"));
        if (usage != null) {
            builder.usage(usage);
        }
        return builder.build();
    }

    private static JsonValue jsonString(String value) {
        return JsonValue.fromJsonNode(TextNode.valueOf(value));
    }

    @SuppressWarnings("deprecation")
    private static OptionalLong maxTokens(ChatCompletionCreateParams params) {
        var maxTokens = params.maxTokens();
        return maxTokens.isPresent() ? OptionalLong.of(maxTokens.orElseThrow()) : OptionalLong.empty();
    }
}
