package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import net.openan.a2at.sdk.observability.A2ATSpan;

class A2ATStreamObserverTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private A2ATStreamObserver observer;
    private io.opentelemetry.api.trace.SpanContext entryContext;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().setTracerProvider(provider).build());
        A2ATSpan entry = new A2ATSpan("SendStreamingMessage", SpanKind.SERVER).open();
        entryContext = entry.spanContext();
        entry.close();
        observer = new A2ATStreamObserver(GlobalOpenTelemetry.getTracer("t"), "SendStreamingMessage",
                SpanKind.SERVER, entryContext, null);
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void eventSpanIsOrphanWithLinkAndCarriesKind() {
        TaskStatusUpdateEvent event = TaskStatusUpdateEvent.builder()
                .taskId("t-1").contextId("c-1")
                .status(new TaskStatus(TaskState.TASK_STATE_WORKING)).build();
        var span = observer.eventSpanBuilder(event).startSpan();
        span.end();
        List<SpanData> ended = exporter.getFinishedSpanItems();
        SpanData data = ended.get(ended.size() - 1);
        assertEquals("SendStreamingMessage-event", data.getName());
        assertEquals(SpanKind.SERVER, data.getKind());
        assertTrue(data.getParentSpanContext().isValid() == false
                || data.getParentSpanContext().getSpanId().equals("0000000000000000"));
        assertEquals(1, data.getLinks().size());
        assertEquals(entryContext, data.getLinks().get(0).getSpanContext());
        assertEquals("statusUpdate", data.getAttributes().get(io.opentelemetry.api.common.AttributeKey
                .stringKey(A2AJavaAttributes.OP_STREAMING_EVENT)));
        assertEquals("t-1", data.getAttributes().get(io.opentelemetry.api.common.AttributeKey
                .stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("TASK_STATE_WORKING", data.getAttributes().get(io.opentelemetry.api.common.AttributeKey
                .stringKey(A2AJavaAttributes.OP_TASK_STATUS_STATE)));
    }

    @Test
    void endStreamSuccessIsOkAndIdempotent() {
        observer.endStream(null);
        observer.endStream(null); // idempotent: only one -end span
        List<SpanData> ended = exporter.getFinishedSpanItems();
        assertEquals(1, ended.stream().filter(d -> d.getName().equals("SendStreamingMessage-end")).count());
        assertEquals(io.opentelemetry.api.trace.StatusCode.OK,
                ended.stream().filter(d -> d.getName().equals("SendStreamingMessage-end")).findFirst()
                        .orElseThrow().getStatus().getStatusCode());
        assertTrue(observer.isTerminated());
    }

    @Test
    void endStreamErrorRecordsExceptionAndCancellationIsExempt() {
        observer.endStream(new CancellationException());
        var cancelEnd = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-end")).findFirst().orElseThrow();
        assertTrue(cancelEnd.getEvents().isEmpty());
        assertNull(cancelEnd.getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey(
                A2AJavaAttributes.OP_ERROR_TYPE)));

        A2ATStreamObserver second = new A2ATStreamObserver(GlobalOpenTelemetry.getTracer("t"),
                "SendStreamingMessage", SpanKind.SERVER, entryContext, null);
        second.endStream(new IllegalStateException("boom"));
        var errorEnd = exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals("SendStreamingMessage-end") && d.getEvents().size() > 0)
                .findFirst().orElseThrow();
        assertEquals("java.lang.IllegalStateException", errorEnd.getAttributes().get(
                io.opentelemetry.api.common.AttributeKey.stringKey(A2AJavaAttributes.OP_ERROR_TYPE)));
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, errorEnd.getStatus().getStatusCode());
    }
}
