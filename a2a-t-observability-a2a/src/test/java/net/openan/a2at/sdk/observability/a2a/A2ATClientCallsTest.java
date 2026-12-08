package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.api.trace.Span;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentMap;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATCurrentSpan;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.CurrentSpans;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.ObservabilitySetup;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATClientCallsTest {

    private static final String REMOTE_TRACE_ID = "0123456789abcdef0123456789abcdef";
    private static final String REMOTE_SPAN_ID = "0123456789abcdef";
    private static final String REMOTE_TP = "00-" + REMOTE_TRACE_ID + "-" + REMOTE_SPAN_ID + "-01";

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private InMemoryMetricReader metricReader;
    private SdkMeterProvider brokenMeterProvider;

    @BeforeEach
    void setUp() throws Exception {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        metricReader = InMemoryMetricReader.create();
        brokenMeterProvider = null;
        Field instruments = A2AHistograms.class.getDeclaredField("INSTRUMENTS");
        instruments.setAccessible(true);
        ((ConcurrentMap<?, ?>) instruments.get(null)).clear();
    }

    @AfterEach
    void tearDown() {
        if (brokenMeterProvider != null) {
            brokenMeterProvider.close();
        }
        provider.close();
        GlobalOpenTelemetry.resetForTest();
        System.clearProperty(ObservabilityRuntime.ENV_MASTER);
        System.clearProperty(ObservabilityRuntime.ENV_TRACE);
    }

    private void installSdk() {
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metricReader).build())
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
    }

    private SpanData find(String name) {
        return exporter.getFinishedSpanItems().stream().filter(d -> d.getName().equals(name))
                .findFirst().orElseThrow();
    }

    @Test
    void startWritesFullParityAttributesInjectsHeadersAndEndsOk() {
        installSdk();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T", Map.of());
        metadata.put("negotiationContext", Map.of("id", "n-1", "round", 1, "performative", "ACCEPT"));
        metadata.put("body", "## 任务类型(Task Type)\n 订单查询");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-custom", "v");

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .taskId("t-1")
                .contextId("c-1")
                .messageId("m-1")
                .role("ROLE_USER")
                .messageMetadata(metadata)
                .extensions(List.of("ext-a", "ext-b"))
                .partsCount(3L)
                .transport("http_json")
                .attributes(Map.of(A2ATAttributes.ATTR_A2A_PROTOCOL, "jsonrpc"))
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        assertNotNull(call.getSpan());
        assertTrue(call.getSpan().isRecording());
        call.close();

        SpanData data = find("SendMessage");
        assertEquals(SpanKind.CLIENT, data.getKind());
        assertEquals(StatusCode.OK, data.getStatus().getStatusCode());
        Attributes attrs = data.getAttributes();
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
        assertEquals("Negotiation-T", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_EXTENSION_NAME)));
        assertEquals("n-1", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_NEGOTIATION_ID)));
        assertEquals(1L, attrs.get(AttributeKey.longKey(A2ATAttributes.ATTR_NEGOTIATION_ROUND)));
        assertEquals("ACCEPT", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_NEGOTIATION_PERFORMATIVE)));
        assertEquals(1L, attrs.get(AttributeKey.longKey(A2ATAttributes.ATTR_NEGOTIATION_TOTAL_ROUNDS)));
        assertEquals("订单查询", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_TASK_TYPE)));
        assertEquals("jsonrpc", attrs.get(AttributeKey.stringKey(A2ATAttributes.ATTR_A2A_PROTOCOL)));
        assertEquals(TracePropagation.traceparentFromSpanContext(call.getSpan().getSpanContext()),
                headers.get(TracePropagation.TRACEPARENT_HEADER));
        assertEquals(1, exporter.getFinishedSpanItems().size());
    }

    @Test
    void nullHeadersAreSelfCreatedAndInjected() {
        installSdk();

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        assertNotNull(call.getHeaders());
        assertNotNull(call.getHeaders().get(TracePropagation.TRACEPARENT_HEADER));
        assertNotNull(call.getSpan());
        call.close();

        assertEquals(1, exporter.getFinishedSpanItems().size());
    }

    @Test
    void bodySeesCallSpanAsCurrentAndScopeRestoredAfterClose() {
        installSdk();

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        Span span = call.getSpan();
        assertNotNull(span);
        assertSame(span, Span.current());
        A2ATCurrentSpan current = CurrentSpans.current();
        assertNotNull(current);
        assertEquals(span.getSpanContext().getTraceId(), current.traceId());
        assertEquals(span.getSpanContext().getSpanId(), current.spanId());
        call.close();

        assertFalse(Span.current().getSpanContext().isValid());
        assertEquals(1, exporter.getFinishedSpanItems().size());
    }

    @Test
    void existingTraceparentHeaderIsUsedAsParentAndNotOverwritten() {
        installSdk();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(TracePropagation.TRACEPARENT_HEADER, REMOTE_TP);

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        assertNotNull(call.getSpan());
        call.close();

        SpanData data = find("SendMessage");
        assertEquals(REMOTE_TRACE_ID, data.getTraceId());
        assertEquals(REMOTE_SPAN_ID, data.getParentSpanId());
        assertEquals(StatusCode.OK, data.getStatus().getStatusCode());
        assertEquals(REMOTE_TP, headers.get(TracePropagation.TRACEPARENT_HEADER));
    }

    @Test
    void missingTraceparentFallsBackToAmbientParent() {
        installSdk();
        Span ambient = ObservabilityRuntime.tracer().spanBuilder("Ambient").startSpan();
        try (var scope = ambient.makeCurrent()) {
            A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                    .headers(new LinkedHashMap<>())
                    .config(A2ATObservabilityConfig.builder().build())
                    .start();
            assertNotNull(call.getSpan());
            call.close();

            SpanData data = find("SendMessage");
            assertEquals(ambient.getSpanContext().getTraceId(), data.getTraceId());
            assertEquals(ambient.getSpanContext().getSpanId(), data.getParentSpanId());
        } finally {
            ambient.end();
        }
    }

    @Test
    void reusingSameHeadersChainsSecondCallUnderFirstSpan() {
        installSdk();
        Map<String, String> headers = new LinkedHashMap<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().build();

        try (A2ATClientCall first = A2ATClientCalls.a2atClientCall("Op1").headers(headers).config(config).start()) {
            assertNotNull(first.getSpan());
        }
        try (A2ATClientCall second = A2ATClientCalls.a2atClientCall("Op2").headers(headers).config(config).start()) {
            assertNotNull(second.getSpan());
        }

        SpanData firstData = find("Op1");
        SpanData secondData = find("Op2");
        assertEquals(firstData.getSpanId(), secondData.getParentSpanId());
        assertEquals(firstData.getTraceId(), secondData.getTraceId());
    }

    @Test
    void errorBeforeCloseMarksErrorRecordsExceptionAndStillRecordsMetrics() {
        installSdk();

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        try {
            throw new IllegalStateException("boom");
        } catch (RuntimeException e) {
            call.error(e);
        } finally {
            call.close();
        }

        SpanData data = find("SendMessage");
        assertEquals(StatusCode.ERROR, data.getStatus().getStatusCode());
        assertEquals("boom", data.getStatus().getDescription());
        assertEquals(1, data.getEvents().size());
        var genAi = metricReader.collectAllMetrics().stream()
                .filter(m -> CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())).findFirst().orElseThrow();
        assertEquals(1, genAi.getHistogramData().getPoints().size());
    }

    @Test
    void cancellationErrorMarksCancelledWithoutExceptionEvent() {
        installSdk();

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("CancelTask")
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        call.error(new CancellationException("op cancelled"));
        call.close();

        SpanData data = find("CancelTask");
        assertEquals(StatusCode.ERROR, data.getStatus().getStatusCode());
        assertEquals("cancelled", data.getStatus().getDescription());
        assertEquals(0, data.getEvents().size());
    }

    @Test
    void traceDisabledSkipsSpanAndInjectionButStillRecordsMetrics() {
        installSdk();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-custom", "v");

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .config(A2ATObservabilityConfig.builder().traceEnabled(false).build())
                .start();
        assertNull(call.getSpan());
        assertEquals(Map.of("x-custom", "v"), headers);
        call.close();
        call.close();

        assertEquals(0, exporter.getFinishedSpanItems().size());
        var metrics = metricReader.collectAllMetrics();
        var genAi = metrics.stream()
                .filter(m -> CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())).findFirst().orElseThrow();
        var task = metrics.stream()
                .filter(m -> CallCore.METRIC_TASK_DURATION.equals(m.getName())).findFirst().orElseThrow();
        assertEquals(1, genAi.getHistogramData().getPoints().size());
        assertEquals(1, task.getHistogramData().getPoints().size());
        assertTrue(genAi.getHistogramData().getPoints().iterator().next().getSum() > 0);
        assertEquals("SendMessage", genAi.getHistogramData().getPoints().iterator().next().getAttributes()
                .get(AttributeKey.stringKey(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME)));
        assertEquals("client", genAi.getHistogramData().getPoints().iterator().next().getAttributes()
                .get(AttributeKey.stringKey(A2ATAttributes.ATTR_SPAN_SIDE)));
    }

    @Test
    void masterSwitchOffIsPureNoop() {
        System.setProperty(ObservabilityRuntime.ENV_MASTER, "false");
        installSdk();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-custom", "v");

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        assertNull(call.getSpan());
        call.close();

        assertEquals(Map.of("x-custom", "v"), headers);
        assertEquals(0, exporter.getFinishedSpanItems().size());
        assertTrue(metricReader.collectAllMetrics().stream().noneMatch(m ->
                CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())
                        || CallCore.METRIC_TASK_DURATION.equals(m.getName())));
    }

    @Test
    void disabledConfigIsPureNoop() {
        installSdk();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-custom", "v");

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .config(A2ATObservabilityConfig.builder().enabled(false).build())
                .start();
        assertNull(call.getSpan());
        call.close();

        assertEquals(Map.of("x-custom", "v"), headers);
        assertEquals(0, exporter.getFinishedSpanItems().size());
        assertTrue(metricReader.collectAllMetrics().stream().noneMatch(m ->
                CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())
                        || CallCore.METRIC_TASK_DURATION.equals(m.getName())));
    }

    @Test
    void spanCreationFailureYieldsNullSpanButBodyAndMetricsContinue() {
        brokenMeterProvider = SdkMeterProvider.builder().registerMetricReader(metricReader).build();
        GlobalOpenTelemetry.set(new OpenTelemetry() {
            @Override
            public TracerProvider getTracerProvider() {
                return new TracerProvider() {
                    @Override
                    public Tracer get(String instrumentationScopeName) {
                        throw new UnsupportedOperationException("broken tracer");
                    }

                    @Override
                    public Tracer get(String instrumentationScopeName, String instrumentationScopeVersion) {
                        throw new UnsupportedOperationException("broken tracer");
                    }
                };
            }

            @Override
            public MeterProvider getMeterProvider() {
                return brokenMeterProvider;
            }

            @Override
            public ContextPropagators getPropagators() {
                return ContextPropagators.noop();
            }
        });

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .config(A2ATObservabilityConfig.builder().build())
                .start();
        assertNull(call.getSpan());
        boolean bodyRan = false;
        try {
            bodyRan = true;
        } finally {
            call.close();
        }

        assertTrue(bodyRan);
        assertEquals(0, exporter.getFinishedSpanItems().size());
        var genAi = metricReader.collectAllMetrics().stream()
                .filter(m -> CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())).findFirst().orElseThrow();
        assertEquals(1, genAi.getHistogramData().getPoints().size());
    }

    @Test
    void metricsOnlyPathTriggersEnsureConfiguredFirst() {
        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(new LinkedHashMap<>())
                .config(A2ATObservabilityConfig.builder().traceEnabled(false).build())
                .start();
        assertNull(call.getSpan());
        call.close();

        assertTrue(ObservabilitySetup.isConfigured());
        assertTrue(GlobalOpenTelemetry.isSet());
        assertEquals(0, exporter.getFinishedSpanItems().size());
    }

    @Test
    void spanFilterDropSkipsSpanAndInjectionButMetricsStillRecord() {
        installSdk();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T", Map.of());
        metadata.put("negotiationContext", Map.of("id", "n-1", "round", 1, "performative", "ACCEPT"));
        List<String> names = new java.util.ArrayList<>();
        List<Map<String, Object>> snapshots = new java.util.ArrayList<>();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-custom", "v");

        A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
                .headers(headers)
                .taskId("t-1")
                .contextId("c-1")
                .messageMetadata(metadata)
                .config(A2ATObservabilityConfig.builder()
                        .spanFilter((name, attrs) -> {
                            names.add(name);
                            snapshots.add(attrs);
                            return false;
                        })
                        .build())
                .start();
        assertNull(call.getSpan());
        call.close();
        call.close();

        assertEquals("SendMessage", names.get(0));
        assertEquals("SendMessage", snapshots.get(0).get(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME));
        assertEquals("t-1", snapshots.get(0).get(A2ATAttributes.ATTR_TASK_ID));
        assertEquals("c-1", snapshots.get(0).get(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID));
        assertEquals("Negotiation-T", snapshots.get(0).get(A2ATAttributes.ATTR_EXTENSION_NAME));
        assertEquals("n-1", snapshots.get(0).get(A2ATAttributes.ATTR_NEGOTIATION_ID));
        assertEquals(Map.of("x-custom", "v"), headers);
        assertEquals(0, exporter.getFinishedSpanItems().size());
        var genAi = metricReader.collectAllMetrics().stream()
                .filter(m -> CallCore.METRIC_GEN_AI_DURATION.equals(m.getName())).findFirst().orElseThrow();
        assertEquals(1, genAi.getHistogramData().getPoints().size());
    }
}
