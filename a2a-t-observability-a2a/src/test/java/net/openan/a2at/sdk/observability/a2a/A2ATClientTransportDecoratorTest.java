package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.LlmUsageStash;
import net.openan.a2at.sdk.observability.LlmUsageStashHolder;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.spec.A2AClientException;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class A2ATClientTransportDecoratorTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private ListAppender<ILoggingEvent> logAppender;
    private Logger a2aLogger;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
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
        LlmUsageStashHolder.clear();
    }

    private ClientCallContext context(String traceparent) {
        Map<String, String> headers = new HashMap<>();
        if (traceparent != null) {
            headers.put("traceparent", traceparent);
        }
        return new ClientCallContext(Map.of(), headers);
    }

    private MessageSendParams params() {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new TextPart("hi")))
                        .messageId("m-1")
                        .contextId("c-1").role(Message.Role.ROLE_USER).build())
                .build();
    }

    private SpanData find(String name) {
        return exporter.getFinishedSpanItems().stream().filter(d -> d.getName().equals(name))
                .findFirst().orElseThrow();
    }

    @Test
    void sendMessageCreatesClientEntrySpanWithAttributesAndExplicitRoot() throws A2AClientException {
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(
                new ScriptedTransport(), A2ATObservabilityConfig.fromEnv());
        decorator.sendMessage(params(), context(null));

        SpanData span = find("SendMessage");
        assertEquals(io.opentelemetry.api.trace.SpanKind.CLIENT, span.getKind());
        assertEquals("SendMessage", span.getAttributes().get(AttributeKey.stringKey(
                A2AJavaAttributes.OP_OPERATION_NAME)));
        assertEquals("c-1", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("m-1", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_USER", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertEquals("http_json", span.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_TRANSPORT)));
        assertEquals("00000000000000000000000000000000", span.getParentSpanContext().getTraceId());
    }

    @Test
    void callerTraceparentBecomesParentAndInjectedIntoDelegateContext() throws A2AClientException {
        AtomicReference<ClientCallContext> seen = new AtomicReference<>();
        ClientTransport delegate = new ScriptedTransport() {
            @Override
            public org.a2aproject.sdk.spec.EventKind sendMessage(MessageSendParams p, ClientCallContext ctx) {
                seen.set(ctx);
                return p.message();
            }
        };
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(
                delegate, A2ATObservabilityConfig.fromEnv());
        decorator.sendMessage(params(), context("00-11111111111111111111111111111111-2222222222222222-01"));

        assertEquals("11111111111111111111111111111111", find("SendMessage").getParentSpanContext().getTraceId());
        assertNotEquals("00-11111111111111111111111111111111-2222222222222222-01",
                seen.get().getHeaders().get("traceparent"));
    }

    @Test
    void streamingProducesEventAndEndSpansWithTerminalStop() throws A2AClientException {
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(
                new ScriptedTransport(), A2ATObservabilityConfig.fromEnv());
        decorator.sendMessageStreaming(params(), e -> { }, e -> { }, context(null));

        assertNotNull(find("SendStreamingMessage"));
        assertEquals(2, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-event")).count());
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK, find("SendStreamingMessage-end")
                .getStatus().getStatusCode());
    }

    @Test
    void doubleDecorationIsCollapsed() throws A2AClientException {
        A2ATClientTransportDecorator first = new A2ATClientTransportDecorator(
                new ScriptedTransport(), A2ATObservabilityConfig.fromEnv());
        A2ATClientTransportDecorator second = new A2ATClientTransportDecorator(
                first, A2ATObservabilityConfig.fromEnv());
        second.getTask(new org.a2aproject.sdk.spec.TaskQueryParams("t-1"), context(null));
        assertEquals(1, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("GetTask")).count());
    }

    @Test
    void cancelledSendMessagePinsM1StatusSemantics() throws A2AClientException {
        ClientTransport delegate = new ScriptedTransport() {
            @Override
            public org.a2aproject.sdk.spec.EventKind sendMessage(MessageSendParams p, ClientCallContext ctx) {
                throw new CancellationException("op cancelled");
            }
        };
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(
                delegate, A2ATObservabilityConfig.fromEnv());

        assertThrows(CancellationException.class, () -> decorator.sendMessage(params(), context(null)));

        SpanData span = find("SendMessage");
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("cancelled", span.getStatus().getDescription());
        assertEquals(0, span.getEvents().size());
    }

    private MessageSendParams paramsWithTaskId(String taskId) {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new TextPart("hi")))
                        .messageId("m-1")
                        .taskId(taskId).contextId("c-1").role(Message.Role.ROLE_USER).build())
                .build();
    }

    private MessageSendParams paramsWithMetadata(Map<String, Object> metadata) {
        return MessageSendParams.builder()
                .message(Message.builder().parts(java.util.List.of(new TextPart("hi")))
                        .messageId("m-1")
                        .contextId("c-1").role(Message.Role.ROLE_USER).metadata(metadata).build())
                .build();
    }

    @Test
    void eventSpanDisabledSkipsEventSpansButKeepsEntryEndAndLogs() throws A2AClientException {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().eventSpanEnabled(false).build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessageStreaming(params(), e -> { }, e -> { }, context(null));

        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().endsWith("-event")).count());
        assertNotNull(find("SendStreamingMessage"));
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK,
                find("SendStreamingMessage-end").getStatus().getStatusCode());
        assertTrue(logAppender.list.stream().anyMatch(e -> e.getFormattedMessage().contains("task.status_changed")),
                "event logs must still fire when event spans are disabled");
    }

    @Test
    void spanFilterDropSkipsEntrySpanStashAndHeaderInjection() throws A2AClientException {
        LlmUsageStashHolder.set(new LlmUsageStash(10, 20, "gpt-x"));
        AtomicReference<ClientCallContext> seen = new AtomicReference<>();
        ClientTransport delegate = new ScriptedTransport() {
            @Override
            public org.a2aproject.sdk.spec.EventKind sendMessage(MessageSendParams p, ClientCallContext ctx) {
                seen.set(ctx);
                return p.message();
            }
        };
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> false)
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(delegate, config);

        org.a2aproject.sdk.spec.EventKind result = decorator.sendMessage(params(), context(null));

        assertNotNull(result);
        assertTrue(exporter.getFinishedSpanItems().stream().noneMatch(d -> d.getName().equals("SendMessage")));
        assertNull(seen.get().getHeaders().get(TracePropagation.TRACEPARENT_HEADER));
        assertNull(LlmUsageStashHolder.getAndClear(), "dropped entry span must also drop the stash");
    }

    @Test
    void spanFilterReceivesOperationAndAttributeSnapshot() throws A2AClientException {
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> snapshots = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    names.add(name);
                    snapshots.add(attrs);
                    return true;
                })
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessage(paramsWithTaskId("t-7"), context(null));

        assertEquals("SendMessage", names.get(0));
        Map<String, Object> snapshot = snapshots.get(0);
        assertEquals("SendMessage", snapshot.get(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME));
        assertEquals("t-7", snapshot.get(A2ATAttributes.ATTR_TASK_ID));
        assertEquals("c-1", snapshot.get(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID));
    }

    @Test
    void spanFilterExceptionStillCreatesSpans() throws A2AClientException {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    throw new IllegalStateException("bad filter");
                })
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessage(params(), context(null));
        assertNotNull(find("SendMessage"));
    }

    @Test
    void spanFilterDropsNegotiationSpanButKeepsEntrySpan() throws A2AClientException {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T", Map.of());
        metadata.put("negotiationContext", Map.of("id", "n-1", "round", 1, "performative", "ACCEPT"));
        ClientTransport delegate = new ScriptedTransport() {
            @Override
            public org.a2aproject.sdk.spec.EventKind sendMessage(MessageSendParams p, ClientCallContext ctx) {
                return Message.builder().parts(java.util.List.of(new TextPart("negotiate")))
                        .messageId("m-2").contextId("c-1").role(Message.Role.ROLE_AGENT)
                        .metadata(metadata).build();
            }
        };
        A2ATObservabilityConfig dropping = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> !name.endsWith("-negotiation"))
                .build();
        new A2ATClientTransportDecorator(delegate, dropping).sendMessage(params(), context(null));
        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendMessage-negotiation")).count());
        assertNotNull(find("SendMessage"));
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("negotiation.message")),
                "spanFilter gates span creation only; the negotiation log still fires");

        exporter.reset();
        new A2ATClientTransportDecorator(delegate, A2ATObservabilityConfig.fromEnv()).sendMessage(params(), context(null));
        assertNotNull(find("SendMessage-negotiation"));
    }

    @Test
    void spanFilterDropsClientEventSpansIndependently() throws A2AClientException {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> !name.endsWith("-event"))
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessageStreaming(params(), e -> { }, e -> { }, context(null));

        assertEquals(0, exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().endsWith("-event")).count());
        assertNotNull(find("SendStreamingMessage"));
        assertNotNull(find("SendStreamingMessage-end"));
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("task.status_changed")),
                "spanFilter must not gate event logs");
    }

    @Test
    void clientEntrySpanCarriesTemplateAttributes() throws A2AClientException {
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(),
                A2ATObservabilityConfig.fromEnv());
        decorator.sendMessage(paramsWithMetadata(
                Map.of("templateUri", "Negotiation-T/target-negotiation/propose/v1")), context(null));

        SpanData span = find("SendMessage");
        assertEquals("Negotiation-T/target-negotiation/propose/v1",
                span.getAttributes().get(AttributeKey.stringKey(A2ATAttributes.ATTR_TEMPLATE_URI)));
        assertEquals("TARGET", span.getAttributes().get(AttributeKey.stringKey(
                A2ATAttributes.ATTR_NEGOTIATION_TYPE)));
    }

    @Test
    void attributeProviderAppendsEntriesOnClientEntrySpan() throws A2AClientException {
        List<String> names = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .attributeProvider((name, attrs) -> {
                    names.add(name);
                    return Map.of("custom.client", "x", "custom.count", 3);
                })
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessage(params(), context(null));

        SpanData span = find("SendMessage");
        assertEquals("x", span.getAttributes().get(AttributeKey.stringKey("custom.client")));
        assertEquals(3L, span.getAttributes().get(AttributeKey.longKey("custom.count")));
        assertEquals("SendMessage", names.get(0));
    }

    @Test
    void attributeProviderFailureKeepsClientSpan() throws A2AClientException {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .attributeProvider((name, attrs) -> {
                    throw new IllegalStateException("provider boom");
                })
                .build();
        A2ATClientTransportDecorator decorator = new A2ATClientTransportDecorator(new ScriptedTransport(), config);
        decorator.sendMessage(params(), context(null));
        assertNotNull(find("SendMessage"));
    }
}
