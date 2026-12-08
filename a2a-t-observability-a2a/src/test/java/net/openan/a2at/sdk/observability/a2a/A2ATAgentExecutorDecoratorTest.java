package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.auth.User;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.EventKind;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATAgentExecutorDecoratorTest {

    private static final String DEFENSIVE_SPAN = "a2at.server.execute";

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private A2ATObservabilityConfig config;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
        config = A2ATObservabilityConfig.fromEnv();
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    private ServerCallContext contextWithHeaders(Map<String, String> headers) {
        Map<String, Object> state = new HashMap<>();
        state.put(org.a2aproject.sdk.transport.rest.context.RestContextKeys.HEADERS_KEY, headers);
        return new ServerCallContext(user(), state, java.util.Set.of());
    }

    private User user() {
        return new User() {
            @Override public boolean isAuthenticated() { return false; }
            @Override public String getUsername() { return "anonymous"; }
        };
    }

    private MessageSendParams paramsWithIds(String taskId, String contextId) {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("hi")))
                        .messageId("m-1")
                        .taskId(taskId).contextId(contextId).role(Message.Role.ROLE_USER).build())
                .build();
    }

    private RequestContext requestContext(String taskId, String contextId) throws Exception {
        Constructor<RequestContext> ctor = RequestContext.class.getDeclaredConstructor(
                MessageSendParams.class, String.class, String.class, String.class,
                Task.class, List.class, ServerCallContext.class);
        ctor.setAccessible(true);
        return ctor.newInstance(null, taskId, contextId, null, null, null, null);
    }

    @Test
    void executeAdoptsRecordingServerEntrySpanFromRegistry() throws Exception {
        AtomicReference<String> currentTraceId = new AtomicReference<>();
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator((ctx, emitter) ->
                currentTraceId.set(Span.current().getSpanContext().getTraceId()), config);
        RequestHandler handlerDelegate = new ScriptedHandler() {
            @Override
            public EventKind onMessageSend(MessageSendParams params, ServerCallContext context) {
                try {
                    executor.execute(requestContext("t-live", "c-live"), null);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return params.message();
            }
        };

        new A2ATRequestHandlerDecorator(handlerDelegate, config)
                .onMessageSend(paramsWithIds("t-live", "c-live"), contextWithHeaders(Map.of()));

        var record = A2ATRequestHandlerDecorator.findRecord("t-live");
        assertNotNull(record);
        assertEquals(record.spanContext().getTraceId(), currentTraceId.get());
        assertEquals("SendMessage", exporter.getFinishedSpanItems().stream()
                .filter(d -> currentTraceId.get().equals(d.getSpanContext().getTraceId()))
                .findFirst().orElseThrow().getName());
    }

    @Test
    void executeAdoptsEntrySpanViaRecordingContextIdFallback() throws Exception {
        AtomicReference<String> currentTraceId = new AtomicReference<>();
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator((ctx, emitter) ->
                currentTraceId.set(Span.current().getSpanContext().getTraceId()), config);
        RequestHandler handlerDelegate = new ScriptedHandler() {
            @Override
            public EventKind onMessageSend(MessageSendParams params, ServerCallContext context) {
                try {
                    executor.execute(requestContext(null, "c-fallback"), null);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return params.message();
            }
        };

        new A2ATRequestHandlerDecorator(handlerDelegate, config)
                .onMessageSend(paramsWithIds("t-any", "c-fallback"), contextWithHeaders(Map.of()));

        var record = A2ATRequestHandlerDecorator.findRecord("t-any");
        assertNotNull(record);
        assertEquals(record.spanContext().getTraceId(), currentTraceId.get());
    }

    @Test
    void executeMissCreatesDefensiveInternalSpan() throws Exception {
        AtomicReference<String> currentTraceId = new AtomicReference<>();
        AtomicBoolean executed = new AtomicBoolean(false);
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator((ctx, emitter) -> {
            executed.set(true);
            currentTraceId.set(Span.current().getSpanContext().getTraceId());
        }, config);

        executor.execute(requestContext("t-miss", "c-miss"), null);

        assertTrue(executed.get());
        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals(DEFENSIVE_SPAN)).findFirst().orElseThrow();
        assertEquals(SpanKind.INTERNAL, span.getKind());
        assertEquals("t-miss", span.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("c-miss", span.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals(currentTraceId.get(), span.getSpanContext().getTraceId());
        assertEquals(StatusCode.OK, span.getStatus().getStatusCode());
    }

    @Test
    void executeMissMarksDefensiveSpanErrorOnA2AError() throws Exception {
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator((ctx, emitter) -> {
            throw new A2AError(-32603, "boom", Map.of());
        }, config);

        assertThrows(A2AError.class, () -> executor.execute(requestContext("t-err", "c-err"), null));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals(DEFENSIVE_SPAN)).findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
    }

    @Test
    void executeEndedEntrySpanHitFallsBackToPlainCall() throws Exception {
        AtomicBoolean currentValid = new AtomicBoolean(true);
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator((ctx, emitter) ->
                currentValid.set(Span.current().getSpanContext().isValid()), config);
        new A2ATRequestHandlerDecorator(new ScriptedHandler(), config)
                .onMessageSend(paramsWithIds("t-end", "c-end"), contextWithHeaders(Map.of()));
        assertNotNull(A2ATRequestHandlerDecorator.findRecord("t-end"));

        executor.execute(requestContext("t-end", "c-end"), null);

        assertFalse(currentValid.get());
        assertTrue(exporter.getFinishedSpanItems().stream()
                .noneMatch(d -> d.getName().equals(DEFENSIVE_SPAN)));
    }

    @Test
    void cancelForwardsBareWithoutSpans() throws Exception {
        AtomicBoolean called = new AtomicBoolean(false);
        A2ATAgentExecutorDecorator executor = new A2ATAgentExecutorDecorator(new AgentExecutor() {
            @Override public void execute(RequestContext ctx, org.a2aproject.sdk.server.tasks.AgentEmitter em) { }
            @Override public void cancel(RequestContext ctx, org.a2aproject.sdk.server.tasks.AgentEmitter em) {
                called.set(true);
            }
        }, config);

        executor.cancel(requestContext("t-cancel", "c-cancel"), null);

        assertTrue(called.get());
        assertTrue(exporter.getFinishedSpanItems().isEmpty());
    }
}
