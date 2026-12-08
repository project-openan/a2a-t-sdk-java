package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.a2aproject.sdk.client.http.A2AHttpClient;
import org.a2aproject.sdk.client.http.A2AHttpResponse;
import org.a2aproject.sdk.client.http.ServerSentEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATPropagatingHttpClientTest {

    private static final String TRACEPARENT = TracePropagation.TRACEPARENT_HEADER;
    private static final String TASK_ID_HEADER = A2ATPropagatingHttpClient.TASK_ID_HEADER;

    private SdkTracerProvider provider;

    @BeforeEach
    void setUp() {
        provider = SdkTracerProvider.builder().build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        System.clearProperty(ObservabilityRuntime.ENV_MASTER);
    }

    @Test
    void postInjectsTraceparentAndTaskIdBeforeIo() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);
        Span span = ObservabilityRuntime.tracer().spanBuilder("op").startSpan();
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("task-9");
        String expected;
        try (Scope ignored = span.makeCurrent()) {
            expected = expectedTraceparent(span.getSpanContext());
            client.createPost().url("https://callback.example/push").body("{}").post();
        } finally {
            span.end();
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        assertEquals(1, fake.ioHeaders.size());
        Map<String, String> sent = fake.ioHeaders.get(0);
        assertEquals(expected, sent.get(TRACEPARENT));
        assertEquals("task-9", sent.get(TASK_ID_HEADER));
    }

    @Test
    void noOverwriteOfExplicitlyAddedHeaders() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);
        Span span = ObservabilityRuntime.tracer().spanBuilder("op").startSpan();
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("task-9");
        try (Scope ignored = span.makeCurrent()) {
            client.createPost().url("https://callback.example/push")
                    .addHeader(TRACEPARENT, "user-traceparent")
                    .addHeader("A2AT-Task-Id", "user-task")
                    .post();
        } finally {
            span.end();
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        Map<String, String> sent = fake.ioHeaders.get(0);
        assertEquals("user-traceparent", headerValue(sent, TRACEPARENT));
        assertEquals("user-task", headerValue(sent, TASK_ID_HEADER));
    }

    @Test
    void otelDisabledLeavesHeadersUntouched() throws Exception {
        System.setProperty(ObservabilityRuntime.ENV_MASTER, "false");
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);
        Span span = ObservabilityRuntime.tracer().spanBuilder("op").startSpan();
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("task-9");
        try (Scope ignored = span.makeCurrent()) {
            client.createPost().url("https://callback.example/push").post();
        } finally {
            span.end();
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        Map<String, String> sent = fake.ioHeaders.get(0);
        assertFalse(sent.containsKey(TRACEPARENT));
        assertFalse(sent.containsKey(TASK_ID_HEADER));
    }

    @Test
    void noCurrentSpanSkipsTraceparentButInjectsTaskId() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("task-9");
        try {
            client.createGet().url("https://callback.example/push").get();
        } finally {
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        Map<String, String> sent = fake.ioHeaders.get(0);
        assertFalse(sent.containsKey(TRACEPARENT));
        assertEquals("task-9", sent.get(TASK_ID_HEADER));
    }

    @Test
    void getDeleteAndAsyncSseInjectBeforeIo() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);
        Span span = ObservabilityRuntime.tracer().spanBuilder("op").startSpan();
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("task-9");
        try (Scope ignored = span.makeCurrent()) {
            client.createGet().url("https://callback.example/get").get();
            client.createDelete().url("https://callback.example/delete").delete();
            CompletableFuture<Void> post = client.createPost()
                    .url("https://callback.example/sse")
                    .postAsyncSSE(event -> {}, error -> {}, () -> {});
            assertTrue(post.isDone());
            CompletableFuture<Void> get = client.createGet()
                    .url("https://callback.example/sse-get")
                    .getAsyncSSE(event -> {}, error -> {}, () -> {});
            assertTrue(get.isDone());
        } finally {
            span.end();
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        assertEquals(4, fake.ioHeaders.size());
        for (Map<String, String> sent : fake.ioHeaders) {
            assertTrue(sent.containsKey(TRACEPARENT));
            assertEquals("task-9", sent.get(TASK_ID_HEADER));
        }
    }

    @Test
    void builderCallsDelegateThrough() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, null);

        client.createPost().url("https://post.example").addHeaders(Map.of("h1", "v1"))
                .addHeader("h2", "v2").body("payload").followRedirects(true);
        client.createGet().url("https://get.example").followRedirects(false);
        client.createDelete().url("https://delete.example");

        assertTrue(fake.ioHeaders.isEmpty());
        assertEquals("https://post.example", fake.lastPost.url);
        assertEquals("payload", fake.lastPost.body);
        assertTrue(fake.lastPost.followRedirects);
        assertEquals("v1", fake.lastPost.headers.get("h1"));
        assertEquals("v2", fake.lastPost.headers.get("h2"));
        assertEquals("https://get.example", fake.lastGet.url);
        assertFalse(fake.lastGet.followRedirects);
        assertEquals("https://delete.example", fake.lastDelete.url);
    }

    @Test
    void taskIdSupplierTakesPrecedenceAndHolderIsFallback() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient supplierClient = new A2ATPropagatingHttpClient(fake, () -> "supplied-task");
        supplierClient.createPost().url("https://callback.example/push").post();

        A2ATPropagatingHttpClient holderClient = new A2ATPropagatingHttpClient(fake, () -> null);
        A2ATPropagatingHttpClient.TASK_ID_HOLDER.set("holder-task");
        try {
            holderClient.createPost().url("https://callback.example/push").post();
        } finally {
            A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
        }

        assertEquals("supplied-task", fake.ioHeaders.get(0).get(TASK_ID_HEADER));
        assertEquals("holder-task", fake.ioHeaders.get(1).get(TASK_ID_HEADER));
    }

    @Test
    void emptySupplierAndHolderValuesAreSkipped() throws Exception {
        FakeClient fake = new FakeClient();
        A2ATPropagatingHttpClient client = new A2ATPropagatingHttpClient(fake, () -> " ");
        client.createPost().url("https://callback.example/push").post();

        Map<String, String> sent = fake.ioHeaders.get(0);
        assertFalse(sent.containsKey(TASK_ID_HEADER));
    }

    private static String expectedTraceparent(SpanContext context) {
        return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-"
                + (context.isSampled() ? "01" : "00");
    }

    private static String headerValue(Map<String, String> headers, String name) {
        return headers.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .findFirst().orElse(null);
    }

    private static final class FakeClient implements A2AHttpClient {
        final List<Map<String, String>> ioHeaders = new ArrayList<>();
        FakeGet lastGet;
        FakePost lastPost;
        FakeDelete lastDelete;

        @Override
        public A2AHttpClient.GetBuilder createGet() {
            lastGet = new FakeGet(this);
            return lastGet;
        }

        @Override
        public A2AHttpClient.PostBuilder createPost() {
            lastPost = new FakePost(this);
            return lastPost;
        }

        @Override
        public A2AHttpClient.DeleteBuilder createDelete() {
            lastDelete = new FakeDelete(this);
            return lastDelete;
        }
    }

    private abstract static class FakeBuilder<B extends A2AHttpClient.Builder<B>> implements A2AHttpClient.Builder<B> {
        final FakeClient client;
        final Map<String, String> headers = new LinkedHashMap<>();
        String url;

        FakeBuilder(FakeClient client) {
            this.client = client;
        }

        @Override
        public B url(String value) {
            this.url = value;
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

        void recordIo() {
            client.ioHeaders.add(new LinkedHashMap<>(headers));
        }

        protected abstract B self();
    }

    private static final class FakeResponse implements A2AHttpResponse {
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

    private static final class FakeGet extends FakeBuilder<A2AHttpClient.GetBuilder>
            implements A2AHttpClient.GetBuilder {
        boolean followRedirects;

        FakeGet(FakeClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.GetBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.GetBuilder followRedirects(boolean value) {
            this.followRedirects = value;
            return this;
        }

        @Override
        public A2AHttpResponse get() throws IOException, InterruptedException {
            recordIo();
            return new FakeResponse();
        }

        @Override
        public CompletableFuture<Void> getAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            recordIo();
            onComplete.run();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class FakePost extends FakeBuilder<A2AHttpClient.PostBuilder>
            implements A2AHttpClient.PostBuilder {
        String body;
        boolean followRedirects;

        FakePost(FakeClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.PostBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder body(String value) {
            this.body = value;
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder followRedirects(boolean value) {
            this.followRedirects = value;
            return this;
        }

        @Override
        public A2AHttpResponse post() throws IOException, InterruptedException {
            recordIo();
            return new FakeResponse();
        }

        @Override
        public CompletableFuture<Void> postAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            recordIo();
            onComplete.run();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class FakeDelete extends FakeBuilder<A2AHttpClient.DeleteBuilder>
            implements A2AHttpClient.DeleteBuilder {
        FakeDelete(FakeClient client) {
            super(client);
        }

        @Override
        protected A2AHttpClient.DeleteBuilder self() {
            return this;
        }

        @Override
        public A2AHttpResponse delete() throws IOException, InterruptedException {
            recordIo();
            return new FakeResponse();
        }
    }
}
