package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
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
import org.slf4j.LoggerFactory;

class A2ATRequestHandlerDecoratorTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private InMemoryMetricReader metricReader;
    private ListAppender<ILoggingEvent> logAppender;
    private Logger a2aLogger;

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
        a2aLogger = (Logger) LoggerFactory.getLogger("net.openan.a2at.sdk.observability");
        logAppender = new ListAppender<>();
        logAppender.start();
        a2aLogger.addAppender(logAppender);
        a2aLogger.setLevel(ch.qos.logback.classic.Level.DEBUG);
    }

    @AfterEach
    void tearDown() {
        a2aLogger.detachAppender(logAppender);
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    private ServerCallContext contextWithHeaders(Map<String, String> headers) {
        Map<String, Object> state = new HashMap<>();
        state.put(org.a2aproject.sdk.transport.rest.context.RestContextKeys.HEADERS_KEY, headers);
        return new ServerCallContext(user(), state, java.util.Set.of());
    }

    private ServerCallContext contextWithState(Map<String, Object> state) {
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
    void stateCarrierTraceparentBecomesEntrySpanParent() {
        Map<String, Object> state = new HashMap<>();
        state.put(A2ATRequestHandlerDecorator.PARENT_TRACEPARENT_STATE_KEY,
                "00-55555555555555555555555555555555-6666666666666666-01");
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(params(), contextWithState(state));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("55555555555555555555555555555555", span.getParentSpanContext().getTraceId());
        assertEquals("6666666666666666", span.getParentSpanContext().getSpanId());
    }

    @Test
    void nestedCallContextStateCarrierBecomesEntrySpanParent() {
        Map<String, Object> state = new HashMap<>();
        state.put("call_context", Map.of(A2ATRequestHandlerDecorator.PARENT_TRACEPARENT_STATE_KEY,
                "00-77777777777777777777777777777777-8888888888888888-01"));
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(params(), contextWithState(state));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("77777777777777777777777777777777", span.getParentSpanContext().getTraceId());
    }

    @Test
    void invalidStateCarrierFallsBackToAmbientParent() {
        Map<String, Object> state = new HashMap<>();
        state.put(A2ATRequestHandlerDecorator.PARENT_TRACEPARENT_STATE_KEY, "not-a-traceparent");
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(params(), contextWithState(state));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertFalse(span.getParentSpanContext().isValid());
    }

    @Test
    void providerReturningSpanContextBecomesEntrySpanParent() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .parentContextProvider(ctx -> SpanContext.create(
                        "99999999999999999999999999999999", "aaaaaaaaaaaaaaaa",
                        TraceFlags.getSampled(), TraceState.getDefault()))
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(Map.of()));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("99999999999999999999999999999999", span.getParentSpanContext().getTraceId());
        assertEquals("aaaaaaaaaaaaaaaa", span.getParentSpanContext().getSpanId());
    }

    @Test
    void providerReturningTraceparentStringBecomesEntrySpanParent() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .parentContextProvider(ctx -> "00-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb-cccccccccccccccc-01")
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(Map.of()));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", span.getParentSpanContext().getTraceId());
    }

    @Test
    void throwingProviderFallsBackToAmbientParent() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .parentContextProvider(ctx -> {
                    throw new IllegalStateException("provider boom");
                })
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(Map.of()));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertFalse(span.getParentSpanContext().isValid());
    }

    @Test
    void noProviderNoCarrierKeepsHeadersParentResolution() {
        Map<String, String> headers = new HashMap<>();
        headers.put("traceparent", "00-dddddddddddddddddddddddddddddddd-eeeeeeeeeeeeeeee-01");
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(headers));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("dddddddddddddddddddddddddddddddd", span.getParentSpanContext().getTraceId());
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

    @Test
    void eventSpanDisabledSkipsServerEventSpansButKeepsEntryEndAndLogs() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().eventSpanEnabled(false).build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(new ScriptedHandler(), config);
        decorator.onMessageSendStream(params(), contextWithHeaders(Map.of())).subscribe(drainingSubscriber());

        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().endsWith("-event")).count());
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage")).findFirst().orElse(null));
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-end")).findFirst().orElseThrow()
                .getStatus().getStatusCode());
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("task.status_changed")),
                "event logs must still fire when event spans are disabled");
    }

    @Test
    void spanFilterDropsServerEntrySpanButBusinessFlowContinues() throws Exception {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> false)
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(new ScriptedHandler(), config);
        org.a2aproject.sdk.spec.EventKind result =
                decorator.onMessageSend(paramsWithIds("t-drop-1"), contextWithHeaders(Map.of()));

        assertNotNull(result);
        assertTrue(exporter.getFinishedSpanItems().stream().noneMatch(d -> d.getName().equals("SendMessage")));
        assertNull(A2ATRequestHandlerDecorator.findRecord("t-drop-1", "c-9"),
                "dropped entry span must not enter the executor registry");
    }

    @Test
    void spanFilterReceivesServerOperationAndAttributeSnapshot() {
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> snapshots = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    names.add(name);
                    snapshots.add(attrs);
                    return true;
                })
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), config);
        decorator.onMessageSend(paramsWithIds("t-8"), contextWithHeaders(Map.of()));

        assertEquals("SendMessage", names.get(0));
        Map<String, Object> snapshot = snapshots.get(0);
        assertEquals("SendMessage", snapshot.get(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME));
        assertEquals("t-8", snapshot.get(A2ATAttributes.ATTR_TASK_ID));
        assertEquals("c-9", snapshot.get(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID));
    }

    @Test
    void spanFilterExceptionStillCreatesServerSpans() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    throw new IllegalStateException("bad filter");
                })
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(Map.of()));
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElse(null));
    }

    @Test
    void spanFilterDropsServerNegotiationSpan() {
        Message negotiationMessage = Message.builder()
                .parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("negotiate")))
                .messageId("m-2").taskId("t-1").contextId("c-1")
                .role(Message.Role.ROLE_AGENT)
                .metadata(Map.of(
                        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T",
                        Map.of(),
                        "negotiationContext", Map.of("id", "n-1", "round", 1, "performative", "ACCEPT")))
                .build();
        RequestHandler delegate = new ScriptedHandler() {
            @Override
            public org.a2aproject.sdk.spec.EventKind onMessageSend(MessageSendParams params, ServerCallContext ctx) {
                return negotiationMessage;
            }
        };
        A2ATObservabilityConfig dropping = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> !name.endsWith("-negotiation"))
                .build();
        new A2ATRequestHandlerDecorator(delegate, dropping)
                .onMessageSend(params(), contextWithHeaders(Map.of()));
        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage-negotiation")).count());
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElse(null));
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("negotiation.message")),
                "spanFilter gates span creation only; the negotiation log still fires");

        exporter.reset();
        new A2ATRequestHandlerDecorator(delegate, A2ATObservabilityConfig.fromEnv())
                .onMessageSend(params(), contextWithHeaders(Map.of()));
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage-negotiation")).findFirst().orElse(null));
    }

    @Test
    void spanFilterDropsServerEventSpansIndependently() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> !name.endsWith("-event"))
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(new ScriptedHandler(), config);
        decorator.onMessageSendStream(params(), contextWithHeaders(Map.of())).subscribe(drainingSubscriber());

        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().endsWith("-event")).count());
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage")).findFirst().orElse(null));
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-end")).findFirst().orElse(null));
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("task.status_changed")),
                "spanFilter must not gate event logs");
    }

    /** v1.2 §12.6: server entry spans gain message_id/role and the template.uri/negotiation.type pair. */
    @Test
    void serverEntrySpanGainsMessageIdRoleAndTemplateAttributes() {
        MessageSendParams params = MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new org.a2aproject.sdk.spec.TextPart("hi")))
                        .messageId("m-1").taskId("t-1").contextId("c-1").role(Message.Role.ROLE_USER)
                        .metadata(Map.of("templateUri", "Negotiation-T/information-negotiation/propose/v1"))
                        .build())
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(
                new ScriptedHandler(), A2ATObservabilityConfig.fromEnv());
        decorator.onMessageSend(params, contextWithHeaders(Map.of()));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals("m-1", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_USER", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertEquals("Negotiation-T/information-negotiation/propose/v1",
                span.getAttributes().get(AttributeKey.stringKey(A2ATAttributes.ATTR_TEMPLATE_URI)));
        assertEquals("INFORMATION", span.getAttributes().get(AttributeKey.stringKey(
                A2ATAttributes.ATTR_NEGOTIATION_TYPE)));
    }

    @Test
    void attributeProviderAppendsEntriesOnServerEntrySpan() {
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> seen = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .attributeProvider((name, attrs) -> {
                    names.add(name);
                    seen.add(attrs);
                    return Map.of("custom.server", 42, "custom.role", "reviewer");
                })
                .build();
        A2ATRequestHandlerDecorator decorator = new A2ATRequestHandlerDecorator(new ScriptedHandler(), config);
        decorator.onMessageSend(params(), contextWithHeaders(Map.of()));

        var span = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElseThrow();
        assertEquals(42L, span.getAttributes().get(AttributeKey.longKey("custom.server")));
        assertEquals("reviewer", span.getAttributes().get(AttributeKey.stringKey("custom.role")));
        assertEquals("SendMessage", names.get(0));
        assertEquals("SendMessage", seen.get(0).get(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME));
    }

    @Test
    void attributeProviderFailureAndNonMapReturnKeepServerSpan() {
        A2ATObservabilityConfig throwing = A2ATObservabilityConfig.builder()
                .attributeProvider((name, attrs) -> {
                    throw new IllegalStateException("provider boom");
                })
                .build();
        new A2ATRequestHandlerDecorator(new ScriptedHandler(), throwing)
                .onMessageSend(params(), contextWithHeaders(Map.of()));
        assertNotNull(exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).findFirst().orElse(null),
                "bad providers must WARN and never lose the span");

        @SuppressWarnings("unchecked")
        BiFunction<String, Map<String, Object>, Map<String, Object>> raw =
                (BiFunction<String, Map<String, Object>, Map<String, Object>>) (BiFunction) (name, attrs) -> "not-a-map";
        A2ATObservabilityConfig nonMap = A2ATObservabilityConfig.builder().attributeProvider(raw).build();
        new A2ATRequestHandlerDecorator(new ScriptedHandler(), nonMap)
                .onMessageSend(params(), contextWithHeaders(Map.of()));
        assertEquals(2, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage")).count());
    }
}
