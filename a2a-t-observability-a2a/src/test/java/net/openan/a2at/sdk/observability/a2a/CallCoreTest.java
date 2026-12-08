package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentMap;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.TracePropagation;
import net.openan.a2at.sdk.observability.a2a.CallCore.ClientCallFields;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CallCoreTest {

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
        System.clearProperty(ObservabilityRuntime.ENV_MASTER);
    }

    private SpanBuilder probeBuilder() {
        return ObservabilityRuntime.tracer().spanBuilder("Probe").setSpanKind(SpanKind.CLIENT);
    }

    private Span probe() {
        return probeBuilder().startSpan();
    }

    private SpanData find(String name) {
        return exporter.getFinishedSpanItems().stream().filter(d -> d.getName().equals(name))
                .findFirst().orElseThrow();
    }

    @Test
    void writeClientCallAttributesWritesFullParityKeySet() {
        ClientCallFields fields = new ClientCallFields("SendMessage", "t-1", "c-1", "m-1", "ROLE_USER",
                List.of("ext-a", "ext-b"), 3L, "http_json", Map.of(), A2ATObservabilityConfig.builder().build());
        SpanBuilder builder = probeBuilder();
        CallCore.writeClientCallAttributes(builder, fields,
                Map.of(A2ATAttributes.ATTR_A2A_PROTOCOL, "jsonrpc", "custom.count", 7));
        builder.startSpan().end();

        Attributes attrs = find("Probe").getAttributes();
        assertEquals("SendMessage", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME)));
        assertEquals("SendMessage", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_OPERATION_NAME)));
        assertEquals("t-1", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("t-1", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_TASK_ID)));
        assertEquals("c-1", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("c-1", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID)));
        assertEquals("m-1", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_USER", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertEquals("ext-a,ext-b", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_EXTENSIONS)));
        assertEquals(3L, attrs.get(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER)));
        assertEquals("http_json", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_TRANSPORT)));
        assertEquals("jsonrpc", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_A2A_PROTOCOL)));
        assertEquals(7L, attrs.get(AttributeKey.longKey("custom.count")));
    }

    @Test
    void writeClientCallAttributesExtractsBusinessAttributesFromMetadata() {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T", Map.of());
        metadata.put("negotiationContext", Map.of("id", "n-1", "round", 1, "performative", "ACCEPT"));
        metadata.put("body", "## 任务类型(Task Type)\n 订单查询");
        ClientCallFields fields = new ClientCallFields("SendMessage", null, null, null, null, null, null, null,
                metadata, A2ATObservabilityConfig.builder().build());
        SpanBuilder builder = probeBuilder();
        CallCore.writeClientCallAttributes(builder, fields, null);
        builder.startSpan().end();

        Attributes attrs = find("Probe").getAttributes();
        assertEquals("Negotiation-T", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_EXTENSION_NAME)));
        assertEquals("n-1", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_NEGOTIATION_ID)));
        assertEquals(1L, attrs.get(AttributeKey.longKey(A2ATAttributes.ATTR_NEGOTIATION_ROUND)));
        assertEquals("ACCEPT", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_NEGOTIATION_PERFORMATIVE)));
        assertEquals(1L, attrs.get(AttributeKey.longKey(A2ATAttributes.ATTR_NEGOTIATION_TOTAL_ROUNDS)));
        assertEquals("订单查询", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_TASK_TYPE)));
    }

    @Test
    void writeClientCallAttributesSkipsAbsentFieldsButAlwaysWritesOperation() {
        ClientCallFields fields = new ClientCallFields("GetTask", "", "", null, null, List.of(), null, null,
                Map.of(), null);
        SpanBuilder builder = probeBuilder();
        CallCore.writeClientCallAttributes(builder, fields, null);
        builder.startSpan().end();

        Attributes attrs = find("Probe").getAttributes();
        assertEquals("GetTask", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME)));
        assertEquals("GetTask", attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_OPERATION_NAME)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertNull(attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_TASK_ID)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertNull(attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_EXTENSIONS)));
        assertNull(attrs.get(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER)));
        assertNull(attrs.get(AttributeKey.stringKey(A2AJavaAttributes.OP_TRANSPORT)));
    }

    @Test
    void writeClientCallAttributesSwallowsExtractionFailuresWithWarn() {
        Map<String, Object> metadata = Map.of("body", "text");
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().taskTypeRegex("[").build();
        ClientCallFields fields = new ClientCallFields("SendMessage", "t-1", null, null, null, null, null, null,
                metadata, config);
        SpanBuilder builder = probeBuilder();
        assertDoesNotThrow(() -> CallCore.writeClientCallAttributes(builder, fields, null));
        builder.startSpan().end();

        assertEquals("t-1", find("Probe").getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
    }

    @Test
    void setCallStatusNullErrorMarksOk() {
        Span span = probe();

        CallCore.setCallStatus(span, null);
        span.end();

        assertEquals(StatusCode.OK, find("Probe").getStatus().getStatusCode());
    }

    @Test
    void setCallStatusCancellationMarksErrorCancelledWithoutExceptionEvent() {
        Span span = probe();

        CallCore.setCallStatus(span, new CancellationException("op cancelled"));
        span.end();

        SpanData data = find("Probe");
        assertEquals(StatusCode.ERROR, data.getStatus().getStatusCode());
        assertEquals("cancelled", data.getStatus().getDescription());
        assertEquals(0, data.getEvents().size());
    }

    @Test
    void setCallStatusOtherErrorRecordsExceptionAndMarksErrorWithMessage() {
        Span span = probe();

        CallCore.setCallStatus(span, new IllegalStateException("boom"));
        span.end();

        SpanData data = find("Probe");
        assertEquals(StatusCode.ERROR, data.getStatus().getStatusCode());
        assertEquals("boom", data.getStatus().getDescription());
        assertEquals(1, data.getEvents().size());
    }

    @Test
    void recordClientCallMetricsRecordsBothHistogramsWithClientSide() {
        long startedNanos = System.nanoTime() - 50_000_000L;

        CallCore.recordClientCallMetrics("SendMessage", startedNanos, A2ATObservabilityConfig.builder().build());

        var metrics = metricReader.collectAllMetrics();
        var genAi = metrics.stream()
                .filter(m -> CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())).findFirst().orElseThrow();
        var task = metrics.stream()
                .filter(m -> CallCore.METRIC_TASK_DURATION.equals(m.getName())).findFirst().orElseThrow();
        assertEquals("s", genAi.getUnit());
        assertEquals("s", task.getUnit());
        var genAiPoint = genAi.getHistogramData().getPoints().iterator().next();
        var taskPoint = task.getHistogramData().getPoints().iterator().next();
        assertEquals("SendMessage", genAiPoint.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME)));
        assertEquals("client", genAiPoint.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_SPAN_SIDE)));
        assertEquals("SendMessage", taskPoint.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME)));
        assertEquals("client", taskPoint.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_SPAN_SIDE)));
        assertTrue(genAiPoint.getSum() > 0);
        assertTrue(taskPoint.getSum() > 0);
    }

    @Test
    void recordClientCallMetricsRespectsConfigMetricGate() {
        CallCore.recordClientCallMetrics("SendMessage", System.nanoTime(),
                A2ATObservabilityConfig.builder().metricEnabled(false).build());

        assertTrue(metricReader.collectAllMetrics().stream().noneMatch(m ->
                CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())
                        || CallCore.METRIC_TASK_DURATION.equals(m.getName())));
    }

    @Test
    void recordClientCallMetricsRespectsRuntimeMasterGate() {
        System.setProperty(ObservabilityRuntime.ENV_MASTER, "false");

        CallCore.recordClientCallMetrics("SendMessage", System.nanoTime(), A2ATObservabilityConfig.builder().build());

        assertTrue(metricReader.collectAllMetrics().stream().noneMatch(m ->
                CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())
                        || CallCore.METRIC_TASK_DURATION.equals(m.getName())));
    }

    @Test
    void injectTraceparentFromSpanWritesValidSpanTraceparent() {
        Span span = probe();
        Map<String, String> headers = new HashMap<>();

        CallCore.injectTraceparentFromSpan(headers, span);
        span.end();

        String expected = TracePropagation.traceparentFromSpanContext(span.getSpanContext());
        assertNotNull(expected);
        assertEquals(expected, headers.get(TracePropagation.TRACEPARENT_HEADER));
        assertTrue(headers.get(TracePropagation.TRACEPARENT_HEADER)
                .matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$"));
    }

    @Test
    void injectTraceparentFromSpanDoesNotOverwriteExistingHeader() {
        Span span = probe();
        Map<String, String> headers = new HashMap<>();
        headers.put(TracePropagation.TRACEPARENT_HEADER,
                "00-11111111111111111111111111111111-2222222222222222-01");

        CallCore.injectTraceparentFromSpan(headers, span);
        span.end();

        assertEquals("00-11111111111111111111111111111111-2222222222222222-01",
                headers.get(TracePropagation.TRACEPARENT_HEADER));
    }

    @Test
    void injectTraceparentFromSpanLeavesHeadersUntouchedForNullOrDisabled() {
        Map<String, String> headers = new HashMap<>();

        CallCore.injectTraceparentFromSpan(headers, null);
        assertTrue(headers.isEmpty());

        System.setProperty(ObservabilityRuntime.ENV_MASTER, "false");
        Span span = probe();
        CallCore.injectTraceparentFromSpan(headers, span);
        span.end();
        assertTrue(headers.isEmpty());
    }
}
