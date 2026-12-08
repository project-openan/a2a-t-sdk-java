package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.client.http.A2AHttpClient;
import org.a2aproject.sdk.client.http.A2AHttpResponse;
import org.a2aproject.sdk.client.http.ServerSentEvent;
import org.a2aproject.sdk.server.tasks.InMemoryPushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.PushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.PushNotificationSender;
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
import org.slf4j.LoggerFactory;

class A2ATPushSenderDecoratorTest {

    private static final String SPAN_NAME = "SendPushNotification";
    private static final String ATTR_PUSH_EVENT_KIND = "gen_ai.agent.a2a.push_notification.event_kind";

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private A2ATObservabilityConfig config;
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
        config = A2ATObservabilityConfig.fromEnv();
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

    @Test
    void asyncDispatchInjectsPendingTraceparentAndTaskIdAcrossThreads() throws Exception {
        CapturingHttpClient capturing = new CapturingHttpClient();
        A2ATPropagatingHttpClient propagating = new A2ATPropagatingHttpClient(capturing, null);
        PushNotificationSender asyncDispatch = (e, t) -> {
            try {
                return CompletableFuture.supplyAsync(() -> {
                    try {
                        propagating.createPost().url("https://callback.example/push").body("{}").post();
                        propagating.createPost().url("https://callback.example/push-2").body("{}").post();
                    } catch (IOException | InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                    return true;
                }).get();
            } catch (InterruptedException | ExecutionException ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException(ex);
            }
        };
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator(asyncDispatch, null, config, propagating);

        assertTrue(decorator.sendNotification(event("t-async", "c-async"), task("t-async", "c-async")));

        var pushSpan = span(SPAN_NAME);
        String expectedTraceparent = "00-" + pushSpan.getSpanContext().getTraceId() + "-"
                + pushSpan.getSpanContext().getSpanId() + "-"
                + (pushSpan.getSpanContext().isSampled() ? "01" : "00");
        assertEquals(2, capturing.ioHeaders.size());
        for (Map<String, String> sent : capturing.ioHeaders) {
            assertEquals(expectedTraceparent, sent.get("traceparent"));
            assertEquals("t-async", sent.get(A2ATPropagatingHttpClient.TASK_ID_HEADER));
        }
    }

    @Test
    void pushInfoPairsConfigIdWithUrlFromSameEntry() {
        TaskPushNotificationConfig first = TaskPushNotificationConfig.builder()
                .id("cfg-first").taskId("t-pair").url("https://callback.example/first").build();
        TaskPushNotificationConfig second = TaskPushNotificationConfig.builder()
                .id("cfg-second").taskId("t-pair").url("https://callback.example/second").build();
        PushNotificationConfigStore multiConfigStore = new PushNotificationConfigStore() {
            @Override
            public TaskPushNotificationConfig setInfo(TaskPushNotificationConfig pushConfig) {
                return pushConfig;
            }

            @Override
            public ListTaskPushNotificationConfigsResult getInfo(ListTaskPushNotificationConfigsParams params) {
                return new ListTaskPushNotificationConfigsResult(List.of(first, second));
            }

            @Override
            public void deleteInfo(String taskId, String pushConfigId) {
            }
        };
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> true, multiConfigStore, config);

        assertTrue(decorator.sendNotification(event("t-pair", "c-pair"), task("t-pair", "c-pair")));

        var pushSpan = span(SPAN_NAME);
        assertEquals("https://callback.example/first", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL)));
        assertEquals("cfg-first", pushSpan.getAttributes().get(
                AttributeKey.stringKey(A2AJavaAttributes.OP_CONFIG_ID)));
    }

    @Test
    void spanFilterDropsPushSpanButDelegateStillCalled() {
        A2ATObservabilityConfig dropping = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> false)
                .build();
        AtomicBoolean delegateCalled = new AtomicBoolean(false);
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator((e, t) -> {
            delegateCalled.set(true);
            return true;
        }, storeWithUrl("t-1", "https://callback.example/push"), dropping);

        assertTrue(decorator.sendNotification(event("t-1", "c-1"), task("t-1", "c-1")));

        assertTrue(delegateCalled.get());
        assertTrue(exporter.getFinishedSpanItems().stream()
                .noneMatch(d -> d.getName().equals(SPAN_NAME)));
        assertTrue(logAppender.list.stream().anyMatch(e ->
                        e.getFormattedMessage().contains("notification.push")),
                "spanFilter gates span creation only; the push log still fires");
    }

    @Test
    void spanFilterReceivesPushAttributeSnapshot() {
        List<Map<String, Object>> snapshots = new java.util.ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    snapshots.add(attrs);
                    return true;
                })
                .build();
        A2ATPushSenderDecorator decorator = new A2ATPushSenderDecorator(
                (e, t) -> true, storeWithUrl("t-1", "https://callback.example/push"), config);

        assertTrue(decorator.sendNotification(event("t-1", "c-1"), task("t-1", "c-1")));

        assertEquals(1, snapshots.size());
        Map<String, Object> snapshot = snapshots.get(0);
        assertEquals(SPAN_NAME, snapshot.get(A2AJavaAttributes.OP_OPERATION_NAME));
        assertEquals("TaskStatusUpdateEvent", snapshot.get(ATTR_PUSH_EVENT_KIND));
        assertEquals("t-1", snapshot.get(A2AJavaAttributes.OP_TASK_ID));
        assertEquals("c-1", snapshot.get(A2AJavaAttributes.OP_CONTEXT_ID));
        assertEquals("https://callback.example/push", snapshot.get(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL));
        assertEquals("cfg-t-1", snapshot.get(A2AJavaAttributes.OP_CONFIG_ID));
    }

    private static final class CapturingHttpClient implements A2AHttpClient {
        final Queue<Map<String, String>> ioHeaders = new ConcurrentLinkedQueue<>();

        @Override
        public A2AHttpClient.GetBuilder createGet() {
            return new CapturingGet(this);
        }

        @Override
        public A2AHttpClient.PostBuilder createPost() {
            return new CapturingPost(this);
        }

        @Override
        public A2AHttpClient.DeleteBuilder createDelete() {
            return new CapturingDelete(this);
        }
    }

    private abstract static class CapturingBuilder<B extends A2AHttpClient.Builder<B>>
            implements A2AHttpClient.Builder<B> {
        final CapturingHttpClient client;
        final Map<String, String> headers = new java.util.LinkedHashMap<>();

        CapturingBuilder(CapturingHttpClient client) {
            this.client = client;
        }

        void recordIo() {
            client.ioHeaders.add(new java.util.LinkedHashMap<>(headers));
        }

        protected abstract B self();

        @Override
        public B url(String value) {
            return self();
        }

        @Override
        public B addHeaders(Map<String, String> values) {
            values.forEach(headers::put);
            return self();
        }

        @Override
        public B addHeader(String name, String value) {
            headers.put(name, value);
            return self();
        }
    }

    private static final class CapturingResponse implements A2AHttpResponse {
        @Override
        public int status() {
            return 200;
        }

        @Override
        public boolean success() {
            return true;
        }

        @Override
        public String body() {
            return "";
        }
    }

    private static final class CapturingGet extends CapturingBuilder<A2AHttpClient.GetBuilder>
            implements A2AHttpClient.GetBuilder {
        CapturingGet(CapturingHttpClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.GetBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.GetBuilder followRedirects(boolean value) {
            return this;
        }

        @Override
        public A2AHttpResponse get() throws IOException, InterruptedException {
            recordIo();
            return new CapturingResponse();
        }

        @Override
        public CompletableFuture<Void> getAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            recordIo();
            onComplete.run();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class CapturingPost extends CapturingBuilder<A2AHttpClient.PostBuilder>
            implements A2AHttpClient.PostBuilder {
        CapturingPost(CapturingHttpClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.PostBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder body(String value) {
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder followRedirects(boolean value) {
            return this;
        }

        @Override
        public A2AHttpResponse post() throws IOException, InterruptedException {
            recordIo();
            return new CapturingResponse();
        }

        @Override
        public CompletableFuture<Void> postAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            recordIo();
            onComplete.run();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class CapturingDelete extends CapturingBuilder<A2AHttpClient.DeleteBuilder>
            implements A2AHttpClient.DeleteBuilder {
        CapturingDelete(CapturingHttpClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.DeleteBuilder self() {
            return this;
        }

        @Override
        public A2AHttpResponse delete() throws IOException, InterruptedException {
            recordIo();
            return new CapturingResponse();
        }
    }
}
