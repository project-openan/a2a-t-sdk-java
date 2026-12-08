package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import java.util.Map;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.jspecify.annotations.Nullable;

/**
 * One transport-agnostic client protocol call (spec §12.1 manual API), returned by
 * {@link A2ATClientCalls#a2atClientCall(String)}; use try-with-resources or manual
 * {@code close()}.
 *
 * <p>Body-exception convention: {@link #error(Throwable)} MUST be called BEFORE {@link #close()}
 * when the protected body threw (first call wins; null is a no-op). Because try-with-resources
 * closes before the catch block runs, the manual pattern is:
 *
 * <pre>{@code
 * A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage").headers(h).start();
 * try {
 *     // body
 * } catch (RuntimeException e) {
 *     call.error(e);
 *     throw e;
 * } finally {
 *     call.close();
 * }
 * }</pre>
 *
 * <p>{@code close()} applies the captured error via M1 status semantics
 * ({@link CallCore#setCallStatus}: {@link java.util.concurrent.CancellationException} → ERROR
 * {@code "cancelled"} without an exception event, any other error → recordException + ERROR +
 * message, none → OK), ends the span, restores the ambient context and ALWAYS records the dual
 * duration metrics — the metric signal is independent of trace (span {@code null} / trace off
 * still records). Metrics are skipped only on the fully disabled pure no-op path (master switch
 * off or {@code config.enabled=false}).
 */
public final class A2ATClientCall implements AutoCloseable {

    private final String operation;
    private final long startedNanos;
    private final A2ATObservabilityConfig config;
    private final boolean metricsSignal;
    private final Map<String, String> headers;
    private final @Nullable Span span;
    private final @Nullable Scope scope;
    private @Nullable Throwable error;
    private boolean closed;

    A2ATClientCall(String operation, long startedNanos, A2ATObservabilityConfig config, boolean metricsSignal,
            Map<String, String> headers, @Nullable Span span, @Nullable Scope scope) {
        this.operation = operation;
        this.startedNanos = startedNanos;
        this.config = config;
        this.metricsSignal = metricsSignal;
        this.headers = headers;
        this.span = span;
        this.scope = scope;
    }

    /** The created CLIENT entry span; {@code null} when trace is off or span creation failed. */
    public @Nullable Span getSpan() {
        return span;
    }

    /**
     * The live outbound header carrier: the map passed via {@code headers(...)} or a
     * self-created LinkedHashMap, with the span's traceparent injected in place
     * (traceparent only, never overwriting an existing entry). Pass this map to the actual
     * transport request.
     */
    public Map<String, String> getHeaders() {
        return headers;
    }

    /**
     * Captures the body exception for close-time status application (first call wins, null is a
     * no-op, ignored after {@link #close()}). Mirrors {@code A2ATSpan.recordError}; the actual
     * exception event / ERROR status is applied by {@link #close()} through
     * {@link CallCore#setCallStatus}.
     */
    public void error(@Nullable Throwable error) {
        if (error == null || closed || this.error != null) {
            return;
        }
        this.error = error;
    }

    /**
     * Applies the captured error (M1 semantics), ends the span, closes the current-scope and
     * records the dual duration metrics — always, even when the span is {@code null}. Idempotent.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try (Scope restore = scope) {
            if (span != null) {
                CallCore.setCallStatus(span, error);
                span.end();
            }
        }
        if (metricsSignal) {
            CallCore.recordClientCallMetrics(operation, startedNanos, config);
        }
    }
}
