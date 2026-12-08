package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.server.tasks.InMemoryPushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.PushNotificationConfigStore;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsResult;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskPushNotificationConfig;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATPushSenderDecoratorTest {

    private static final String SPAN_NAME = "SendPushNotification";
    private static final String ATTR_PUSH_EVENT_KIND = "gen_ai.agent.a2a.push_notification.event_kind";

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

    private TaskStatusUpdateEvent event(String taskId, String contextId) {
        return TaskStatusUpdateEvent.builder()
                .taskId(taskId).contextId(contextId)
                .status(new TaskStatus(TaskState.TASK_STATE_WORKING)).build();
    }

    private Task task(String id, String contextId) {
        return Task.builder().id(id).contextId(contextId)
                .status(new TaskStatus(TaskState.TASK_STATE_WORKING)).build();
    }

    private InMemoryPushNotificationConfigStore storeWithUrl(String taskId, String url) {
        InMemoryPushNotificationConfigStore store = new InMemoryPushNotificationConfigStore();
        store.setInfo(TaskPushNotificationConfig.builder()
                .id("cfg-" + taskId).taskId(taskId).url(url).build());
        return store;
    }

    private io.opentelemetry.sdk.trace.data.SpanData span(String name) {
        return exporter.getFinishedSpanItems().stream()
                .filter(d -> d.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void sendNotificationSuccessMarksOkWithUrlAndActivatesSpan() {
        InMemoryPushNotificationConfigStore store = storeWithUrl("t-1", "https://callback.example/push");
        AtomicReference<String> currentTraceId = new AtomicReference<>();
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> {
            currentTraceId.set(Span.current().getSpanContext().getTraceId());
            return true;
        }, store, config);

        boolean delivered = decorator.sendNotification(event("t-1", "c-1"), task("t-1", "c-1"));

        assertTrue(delivered);
        var pushSpan = span(SPAN_NAME);
        assertEquals(SpanKind.CLIENT, pushSpan.getKind());
        assertEquals("SendPushNotification", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_OPERATION_NAME)));
        assertEquals("TaskStatusUpdateEvent", pushSpan.getAttributes().get(
                AttributeKey.stringKey(ATTR_PUSH_EVENT_KIND)));
        assertEquals("t-1", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("c-1", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("https://callback.example/push", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL)));
        assertEquals("cfg-t-1", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONFIG_ID)));
        assertEquals(currentTraceId.get(), pushSpan.getSpanContext().getTraceId());
        assertEquals(StatusCode.OK, pushSpan.getStatus().getStatusCode());
    }

    @Test
    void sendNotificationFailureMarksDeliveryFailed() {
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> false, null, config);

        boolean delivered = decorator.sendNotification(event("t-2", "c-2"), task("t-2", "c-2"));

        assertFalse(delivered);
        var pushSpan = span(SPAN_NAME);
        assertEquals(StatusCode.ERROR, pushSpan.getStatus().getStatusCode());
        assertEquals("delivery_failed", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_ERROR_TYPE)));
        assertNull(pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL)));
    }

    @Test
    void sendNotificationExceptionRecordsDeliveryFailedAndRethrows() {
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> {
            throw new IllegalStateException("transport down");
        }, null, config);

        assertThrows(IllegalStateException.class,
                () -> decorator.sendNotification(event("t-3", "c-3"), task("t-3", "c-3")));

        var pushSpan = span(SPAN_NAME);
        assertEquals(StatusCode.ERROR, pushSpan.getStatus().getStatusCode());
        assertEquals("delivery_failed", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_ERROR_TYPE)));
        assertFalse(pushSpan.getEvents().isEmpty());
    }

    @Test
    void sendNotificationOmitsUrlWhenStoreQueryFails() {
        PushNotificationConfigStore brokenStore = new InMemoryPushNotificationConfigStore() {
            @Override
            public ListTaskPushNotificationConfigsResult getInfo(ListTaskPushNotificationConfigsParams params) {
                throw new IllegalStateException("store down");
            }
        };
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> true, brokenStore, config);

        boolean delivered = decorator.sendNotification(event("t-4", "c-4"), task("t-4", "c-4"));

        assertTrue(delivered);
        var pushSpan = span(SPAN_NAME);
        assertEquals(StatusCode.OK, pushSpan.getStatus().getStatusCode());
        assertNull(pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL)));
        assertNull(pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONFIG_ID)));
    }

    @Test
    void sendNotificationExposesTaskIdToPropagatingClientAndClearsAfter() {
        AtomicReference<String> seenByDelegate = new AtomicReference<>();
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> {
            seenByDelegate.set(A2ATPropagatingHttpClient.TASK_ID_HOLDER.get());
            return true;
        }, null, config);

        boolean delivered = decorator.sendNotification(event("t-holder", "c-holder"), task("t-holder", "c-holder"));

        assertTrue(delivered);
        assertEquals("t-holder", seenByDelegate.get());
        assertNull(A2ATPropagatingHttpClient.TASK_ID_HOLDER.get());
    }

    @Test
    void sendNotificationExtractsIdsFromEventWhenTaskMissing() {
        InMemoryPushNotificationConfigStore store = storeWithUrl("t-evt", "https://callback.example/event");
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> true, store, config);

        boolean delivered = decorator.sendNotification(event("t-evt", "c-evt"), null);

        assertTrue(delivered);
        var pushSpan = span(SPAN_NAME);
        assertEquals("t-evt", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("c-evt", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("https://callback.example/event", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL)));
    }
}
