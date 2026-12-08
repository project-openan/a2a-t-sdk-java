package net.openan.a2at.sdk.observability.a2a;

import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link A2AHttpClient} decorator injecting W3C {@code traceparent} and {@code a2at-task-id} headers
 * into outgoing push notification HTTP requests. Mirrors the a2a-java 1.5.1
 * {@code OpenTelemetryA2AHttpClient} delegate pattern: {@code create*} delegate to the wrapped client
 * and every returned builder is wrapped so that the headers are injected immediately before the
 * actual IO call ({@code post/get/delete/postAsyncSSE/getAsyncSSE}). No-overwrite: headers
 * explicitly added through the wrapper are never replaced. Observability runtime disabled →
 * requests pass through untouched.
 *
 * <p>Header values resolve per IO call: the dynamically active span wins for {@code traceparent}
 * ({@link CurrentSpans#current()} via {@link TracePropagation#traceparentFromSpanContext};
 * {@code null}/invalid → omitted); otherwise the pending injection captured by
 * {@link #setPendingInjection(String, String)} is used, and the same pending task id backs
 * {@code a2at-task-id} when the constructor supplier and {@link #TASK_ID_HOLDER} (synchronous
 * paths) yield nothing. Pending values are retained until
 * {@link #clearPendingInjection()} — a2a-java {@code BasePushNotificationSender} dispatches push
 * HTTP IO on {@code ForkJoinPool.commonPool()} where thread-bound context is invisible, and one
 * send may fan out to several requests.
 *
 * <p>Wiring (user-side, see a2a-java {@code BasePushNotificationSender}): construct
 * {@code new A2ATPropagatingHttpClient(delegateClient, taskIdSupplier)}, pass it to
 * {@code BasePushNotificationSender(store, propagatingClient, validator)} and wrap that sender in
 * {@link A2ATPushSenderDecorator} (4-arg constructor) which captures and clears the pending
 * injection around each send.
 */
public final class A2ATPropagatingHttpClient implements A2AHttpClient {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");

    /** Header carrying the a2at task id on outgoing push notification requests. */
    public static final String TASK_ID_HEADER = "a2at-task-id";

    /**
     * Task id set by {@link A2ATPushSenderDecorator} around the delegate send call and cleared
     * afterwards; serves synchronous wiring only (invisible on dispatch threads).
     */
    public static final ThreadLocal<@Nullable String> TASK_ID_HOLDER = new ThreadLocal<>();

    private final A2AHttpClient delegate;
    private final @Nullable Supplier<@Nullable String> taskIdSupplier;
    private final AtomicReference<@Nullable PendingInjection> pendingInjection = new AtomicReference<>();

    /** Values eagerly captured on the sending thread for injection from dispatch threads. */
    private record PendingInjection(@Nullable String traceparent, @Nullable String taskId) {
    }

    public A2ATPropagatingHttpClient(A2AHttpClient delegate, @Nullable Supplier<@Nullable String> taskIdSupplier) {
        while (delegate instanceof A2ATPropagatingHttpClient propagating) {
            delegate = propagating.delegate;
        }
        this.delegate = delegate;
        this.taskIdSupplier = taskIdSupplier;
    }

    /**
     * Stores the traceparent/taskId pair captured on the sending thread so IO calls dispatched onto
     * other threads can inject them; retained (per-request no-overwrite still applies) until
     * {@link #clearPendingInjection()} so one send can fan out to multiple requests.
     */
    public void setPendingInjection(@Nullable String traceparent, @Nullable String taskId) {
        pendingInjection.set(new PendingInjection(traceparent, taskId));
    }

    /** Clears the pending injection once the send window completes. */
    public void clearPendingInjection() {
        pendingInjection.set(null);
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
        String supplied = null;
        if (taskIdSupplier != null) {
            try {
                supplied = taskIdSupplier.get();
            } catch (RuntimeException e) {
                LOG.warn("a2at: taskIdSupplier failed; ignoring supplied task id", e);
                supplied = null;
            }
        }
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
            PendingInjection pending = pendingInjection.get();
            if (!seenHeaderNames.contains(TracePropagation.TRACEPARENT_HEADER)) {
                String traceparent = traceparentOrPending(pending);
                if (traceparent != null) {
                    delegate.addHeader(TracePropagation.TRACEPARENT_HEADER, traceparent);
                    seenHeaderNames.add(TracePropagation.TRACEPARENT_HEADER);
                }
            }
            if (!seenHeaderNames.contains(TASK_ID_HEADER)) {
                String taskId = effectiveTaskIdOrPending(pending);
                if (taskId != null) {
                    delegate.addHeader(TASK_ID_HEADER, taskId);
                    seenHeaderNames.add(TASK_ID_HEADER);
                }
            }
        }
    }

    /**
     * Dynamically active span wins; otherwise the pending value captured on the sending thread.
     */
    private @Nullable String traceparentOrPending(@Nullable PendingInjection pending) {
        A2ATCurrentSpan current = CurrentSpans.current();
        if (current != null) {
            String dynamic = current.traceparent();
            if (dynamic != null) {
                return dynamic;
            }
        }
        return pending == null ? null : pending.traceparent();
    }

    /** Synchronous mechanisms (supplier, then {@link #TASK_ID_HOLDER}) win; pending is the fallback. */
    private @Nullable String effectiveTaskIdOrPending(@Nullable PendingInjection pending) {
        String sync = effectiveTaskId();
        if (sync != null) {
            return sync;
        }
        return pending == null ? null : pending.taskId();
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
