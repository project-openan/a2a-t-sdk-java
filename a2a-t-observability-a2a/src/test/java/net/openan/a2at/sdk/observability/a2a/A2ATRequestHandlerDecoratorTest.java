package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.User;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.a2aproject.sdk.spec.TaskIdParams;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATRequestHandlerDecoratorTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private InMemoryMetricReader metricReader;

    @BeforeEach
    void setUp() throws Exception {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        metricReader = InMemoryMetricReader.create();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metricReader).build())
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
        Field instruments = A2AHistograms.class.getDeclaredField("INSTRUMENTS");
        instruments.setAccessible(true);
        ((ConcurrentMap<?, ?>) instruments.get(null)).clear();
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

    private MessageSendParams params() {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("hi")))
                        .messageId("m-1")
                        .contextId("c-1").role(Message.Role.ROLE_USER).build())
                .build();
    }

    private MessageSendParams paramsWithIds(String taskId) {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("hi")))
                        .messageId("m-1")
                        .taskId(taskId).contextId("c-9").role(Message.Role.ROLE_USER).build())
                .build();
    }

    private Flow.Subscriber<StreamingEventKind> drainingSubscriber() {
        return new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(StreamingEventKind e) { }
            @Override public void onError(Throwable t) { }
            @Override public void onComplete() { }
        };
    }

    @Test
    void onMessageSendCreatesServerSpanWithParentFromHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("traceparent", "00-33333333333333333333333333333333-4444444444444444-01");
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(params(), contextWithHeaders(headers));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals(io.opentelemetry.api.trace.SpanKind.SERVER, span.getKind());
        assertEquals("33333333333333333333333333333333", span.getParentSpanContext().getTraceId());
        assertEquals("server", span.getAttributes().get(AttributeKey.stringKey(A2ATAttributes.ATTR_SPAN_SIDE)));
    }

    @Test
    void onMessageSendStreamEmitsEventAndEndSpans() {
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        Flow.Publisher<StreamingEventKind> publisher =
                decorator.onMessageSendStream(params(), contextWithHeaders(Map.of()));
        publisher.subscribe(drainingSubscriber());

        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage")).findFirst().orElse(null));
        assertEquals(2, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-event")).count());
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-end")).findFirst().orElseThrow()
                .getStatus().getStatusCode());
    }

    @Test
    void onSubscribeToTaskEmitsEventAndEndSpans() {
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        Flow.Publisher<StreamingEventKind> publisher =
                decorator.onSubscribeToTask(new TaskIdParams("t-1"), contextWithHeaders(Map.of()));
        publisher.subscribe(drainingSubscriber());

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SubscribeToTask")).findFirst().orElseThrow();
        assertEquals(io.opentelemetry.api.trace.SpanKind.SERVER, span.getKind());
        assertEquals(2, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SubscribeToTask-event")).count());
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SubscribeToTask-end")).findFirst().orElseThrow()
                .getStatus().getStatusCode());
    }

    @Test
    void recordsTaskRequestDurationWithServerSideAtStreamEnd() {
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSendStream(params(), contextWithHeaders(Map.of())).subscribe(drainingSubscriber());

        var metrics = metricReader.collectAllMetrics();
        var histogram = metrics.stream()
                .filter(m -> A2ATRequestHandlerDecorator.METRIC_TASK_DURATION.equals(m.getName()))
                .findFirst().orElseThrow();
        var point = histogram.getHistogramData().getPoints().iterator().next();
        assertEquals("server", point.getAttributes().get(AttributeKey.stringKey(A2ATAttributes.ATTR_SPAN_SIDE)));
        assertTrue(metrics.stream().noneMatch(m ->
                A2ATClientTransportDecorator.METRIC_GEN_AI_DURATION.equals(m.getName())));
    }

    @Test
    void authorizeTaskAccessDelegates() {
        AtomicBoolean called = new AtomicBoolean(false);
        RequestHandler delegate = new ScriptedHandler() {
            @Override public void authorizeTaskAccess(String taskId, ServerCallContext ctx,
                    org.a2aproject.sdk.server.auth.TaskOperation op) { called.set(true); }
        };
        new A2ATRequestHandlerDecorator(delegate, A2ATObservabilityConfig.fromEnv())
                .authorizeTaskAccess("t-1", contextWithHeaders(Map.of()),
                        org.a2aproject.sdk.server.auth.TaskOperation.GET_TASK);
        assertTrue(called.get());
    }

    @Test
    void registryRecordsEntrySpanForTaskAndContextIds() {
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(paramsWithIds("t-9"), contextWithHeaders(Map.of()));

        var record = A2ATRequestHandlerDecorator.findRecord("t-9");
        assertNotNull(record);
        assertEquals("SendMessage", record.operationName());
        assertEquals("c-9", record.conversationId());
        assertTrue(record.spanContext().isValid());
        assertNull(A2ATRequestHandlerDecorator.findRecord("missing", "c-9"));
    }

    @Test
    void messageEventEnrichmentCarriesExtensionNameOnEventSpan() {
        Message negotiationMessage = Message.builder()
                .parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("negotiate")))
                .messageId("m-2").taskId("t-1").contextId("c-1")
                .role(Message.Role.ROLE_AGENT)
                .metadata(Map.of(
                        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T",
                        Map.of()))
                .build();
        RequestHandler delegate = new ScriptedHandler() {
            @Override
            public Flow.Publisher<StreamingEventKind> onMessageSendStream(MessageSendParams params,
                    ServerCallContext context) {
                return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                    @Override public void request(long n) {
                        subscriber.onNext(negotiationMessage);
                        subscriber.onNext(TaskStatusUpdateEvent.builder()
                                .taskId("t-1").contextId("c-1")
                                .status(new TaskStatus(TaskState.TASK_STATE_COMPLETED)).build());
                        subscriber.onComplete();
                    }
                    @Override public void cancel() { }
                });
            }
        };
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                delegate, A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSendStream(params(), contextWithHeaders(Map.of())).subscribe(drainingSubscriber());

        var eventSpan = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-event")
                        && "message".equals(d.getAttributes().get(AttributeKey.stringKey(
                                A2AJavaAttributes.OP_STREAMING_EVENT))))
                .findFirst().orElseThrow();
        assertEquals("Negotiation-T", eventSpan.getAttributes().get(AttributeKey.stringKey(
                A2ATAttributes.ATTR_EXTENSION_NAME)));
    }
}
