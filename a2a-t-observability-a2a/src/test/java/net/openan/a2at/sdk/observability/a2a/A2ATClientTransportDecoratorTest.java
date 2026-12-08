package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.spec.A2AClientException;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATClientTransportDecoratorTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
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
}
