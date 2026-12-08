package net.openan.a2at.sdk.observability.a2a;

import java.io.IOException;import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.openan.a2at.sdk.observability.A2ATCurrentSpan;
import net.openan.a2at.sdk.observability.CurrentSpans;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.a2aproject.sdk.client.http.A2AHttpClient;
import org.a2aproject.sdk.client.http.A2AHttpResponse;
import org.a2aproject.sdk.client.http.ServerSentEvent;
import org.jspecify.annotations.Nullable;

/**
 * {@link A2AHttpClient} decorator injecting W3C {@code traceparent} (from the current a2at span) and
 * {@code a2at-task-id} headers into outgoing push notification HTTP requests. Mirrors the a2a-java
 * 1.5.1 {@code OpenTelemetryA2AHttpClient} delegate pattern: {@code create*} delegate to the wrapped
 * client and every returned builder is wrapped so that {@code traceparent} and {@code a2at-task-id}
 * are injected immediately before the actual IO call ({@code post/get/delete/postAsyncSSE/
 * getAsyncSSE}). No-overwrite: headers explicitly added through the wrapper are never replaced.
 * Observability runtime disabled → requests pass through untouched.
 *
 * <p>Traceparent comes from {@link CurrentSpans#current()} via
 * {@link TracePropagation#traceparentFromSpanContext} ({@code null}/invalid → omitted). The task id
 * is resolved from the constructor supplier first, falling back to {@link #TASK_ID_HOLDER}.
 *
 * <p>Wiring (user-side, see a2a-java {@code BasePushNotificationSender}): construct
 * {@code new A2ATPropagatingHttpClient(delegateClient, taskIdSupplier)}, pass it to
 * {@code BasePushNotificationSender(store, propagatingClient, validator)} and wrap that sender in
 * {@link A2ATPushSenderDecorator}. The decorator sets {@link #TASK_ID_HOLDER} around the delegate
 * send call. ThreadLocal caveat: injection only sees the task id when the HTTP call runs on the
 * thread that invoked {@code sendNotification} (e.g. synchronous executors, not async dispatch).
 */
public final class A2ATPropagatingHttpClient implements A2AHttpClient {

    /** Header carrying the a2at task id on outgoing push notification requests. */
    public static final String TASK_ID_HEADER = "a2at-task-id";

    /**
     * Task id set by {@link A2ATPushSenderDecorator} around the delegate send call and cleared
     * afterwards; may also be set by user wiring when no supplier is convenient.
     */
    public static final ThreadLocal<@Nullable String> TASK_ID_HOLDER = new ThreadLocal<>();

    private final A2AHttpClient delegate;
    private final @Nullable Supplier<@Nullable String> taskIdSupplier;

    public A2ATPropagatingHttpClient(A2AHttpClient delegate, @Nullable Supplier<@Nullable String> taskIdSupplier) {
        while (delegate instanceof A2ATPropagatingHttpClient propagating) {
            delegate = propagating.delegate;
        }
        this.delegate = delegate;
        this.taskIdSupplier = taskIdSupplier;
    }

    @Override
    public A2AHttpClient.GetBuilder createGet() {
        return new WrappingGetBuilder(delegate.createGet());
    }

    @Override
    public A2AHttpClient.PostBuilder createPost() {
        return new WrappingPostBuilder(delegate.createPost());
    }

    @Override
    public A2AHttpClient.DeleteBuilder createDelete() {
        return new WrappingDeleteBuilder(delegate.createDelete());
    }

    private @Nullable String effectiveTaskId() {
        String supplied = taskIdSupplier == null ? null : taskIdSupplier.get();
        if (supplied != null && !supplied.isBlank()) {
            return supplied.trim();
        }
        String held = TASK_ID_HOLDER.get();
        return held == null || held.isBlank() ? null : held.trim();
    }

    private abstract class WrappingBuilder<S extends A2AHttpClient.Builder<S>>
            implements A2AHttpClient.Builder<S> {

        private final A2AHttpClient.Builder<S> delegate;
        private final Set<String> seenHeaderNames = new HashSet<>();

        WrappingBuilder(A2AHttpClient.Builder<S> delegate) {
            this.delegate = delegate;
        }

        @Override
        public S url(String url) {
            delegate.url(url);
            return self();
        }

        @Override
        public S addHeaders(Map<String, String> headers) {
            if (headers != null) {
                headers.keySet().forEach(name -> seenHeaderNames.add(name.toLowerCase(Locale.ROOT)));
            }
            delegate.addHeaders(headers);
            return self();
        }

        @Override
        public S addHeader(String name, String value) {
            seenHeaderNames.add(name.toLowerCase(Locale.ROOT));
            delegate.addHeader(name, value);
            return self();
        }

        protected abstract S self();

        /** Injects propagation headers into the delegate builder right before the actual IO call. */
        void injectBeforeIo() {
            if (!ObservabilityRuntime.isTraceEnabled()) {
                return;
            }
            if (!seenHeaderNames.contains(TracePropagation.TRACEPARENT_HEADER)) {
                A2ATCurrentSpan current = CurrentSpans.current();
                if (current != null) {
                    String traceparent = current.traceparent();
                    if (traceparent != null) {
                        delegate.addHeader(TracePropagation.TRACEPARENT_HEADER, traceparent);
                        seenHeaderNames.add(TracePropagation.TRACEPARENT_HEADER);
                    }
                }
            }
            if (!seenHeaderNames.contains(TASK_ID_HEADER)) {
                String taskId = effectiveTaskId();
                if (taskId != null) {
                    delegate.addHeader(TASK_ID_HEADER, taskId);
                    seenHeaderNames.add(TASK_ID_HEADER);
                }
            }
        }
    }

    private final class WrappingGetBuilder extends WrappingBuilder<A2AHttpClient.GetBuilder>
            implements A2AHttpClient.GetBuilder {

        private final A2AHttpClient.GetBuilder delegate;

        WrappingGetBuilder(A2AHttpClient.GetBuilder delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        protected A2AHttpClient.GetBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.GetBuilder followRedirects(boolean followRedirects) {
            delegate.followRedirects(followRedirects);
            return this;
        }

        @Override
        public A2AHttpResponse get() throws IOException, InterruptedException {
            injectBeforeIo();
            return delegate.get();
        }

        @Override
        public CompletableFuture<Void> getAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            injectBeforeIo();
            return delegate.getAsyncSSE(onEvent, onError, onComplete);
        }
    }

    private final class WrappingPostBuilder extends WrappingBuilder<A2AHttpClient.PostBuilder>
            implements A2AHttpClient.PostBuilder {

        private final A2AHttpClient.PostBuilder delegate;

        WrappingPostBuilder(A2AHttpClient.PostBuilder delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        protected A2AHttpClient.PostBuilder self() {
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder body(String body) {
            delegate.body(body);
            return this;
        }

        @Override
        public A2AHttpClient.PostBuilder followRedirects(boolean followRedirects) {
            delegate.followRedirects(followRedirects);
            return this;
        }

        @Override
        public A2AHttpResponse post() throws IOException, InterruptedException {
            injectBeforeIo();
            return delegate.post();
        }

        @Override
        public CompletableFuture<Void> postAsyncSSE(Consumer<ServerSentEvent> onEvent,
                Consumer<Throwable> onError, Runnable onComplete) throws IOException, InterruptedException {
            injectBeforeIo();
            return delegate.postAsyncSSE(onEvent, onError, onComplete);
        }
    }

    private final class WrappingDeleteBuilder extends WrappingBuilder<A2AHttpClient.DeleteBuilder>
            implements A2AHttpClient.DeleteBuilder {

        private final A2AHttpClient.DeleteBuilder delegate;

        WrappingDeleteBuilder(A2AHttpClient.DeleteBuilder delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        protected A2AHttpClient.DeleteBuilder self() {
            return this;
        }

        @Override
        public A2AHttpResponse delete() throws IOException, InterruptedException {
            injectBeforeIo();
            return delegate.delete();
        }
    }
}
