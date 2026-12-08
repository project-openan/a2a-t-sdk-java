package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Shared streaming observer: {name}-event (orphan + addLink) and {name}-end, mirroring a2a-java 1.5.1 extras. */
public final class A2ATStreamObserver {

    private static final Logger LOG = LoggerFactory.getLogger(A2ATStreamObserver.class);

    private final Tracer tracer;
    private final String spanName;
    private final SpanKind kind;
    private final SpanContext entrySpanContext;
    private final @Nullable UnaryOperator<SpanBuilder> enricher;
    private final AtomicBoolean terminated = new AtomicBoolean(false);

    public A2ATStreamObserver(Tracer tracer, String spanName, SpanKind kind, SpanContext entrySpanContext,
            @Nullable UnaryOperator<SpanBuilder> enricher) {
        this.tracer = tracer;
        this.spanName = spanName;
        this.kind = kind;
        this.entrySpanContext = entrySpanContext;
        this.enricher = enricher;
    }

    /** The {@code {name}-event} span name; decorators reuse it for spanFilter gating (spec §12.5). */
    public String eventSpanName() {
        return spanName + "-event";
    }

    public SpanBuilder eventSpanBuilder(StreamingEventKind event) {
        SpanBuilder builder = tracer.spanBuilder(eventSpanName()).setSpanKind(kind);
        builder.addLink(entrySpanContext);
        builder.setAttribute(A2AJavaAttributes.OP_STREAMING_EVENT, event.kind());
        A2AJavaAttributeExtractors.applyEventAttributes(builder, event);
        if (enricher != null) {
            try {
                builder = enricher.apply(builder);
            } catch (RuntimeException e) {
                LOG.warn("a2at: stream event enrichment failed", e);
            }
        }
        return builder;
    }

    public void endStream(@Nullable Throwable error) {
        if (!terminated.compareAndSet(false, true)) {
            return;
        }
        try {
            SpanBuilder builder = tracer.spanBuilder(spanName + "-end").setSpanKind(kind);
            builder.addLink(entrySpanContext);
            Span span = builder.startSpan();
            try (var scope = span.makeCurrent()) {
                if (error == null) {
                    span.setStatus(StatusCode.OK);
                } else if (error instanceof CancellationException) {
                    // cancellation: no error semantics (a2a-java aligned)
                } else {
                    span.setAttribute(A2AJavaAttributes.OP_ERROR_TYPE, error.getClass().getName());
                    span.recordException(error);
                    span.setStatus(StatusCode.ERROR, String.valueOf(error.getMessage()));
                }
            } finally {
                span.end();
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to emit stream end span", e);
        }
    }

    public boolean isTerminated() {
        return terminated.get();
    }
}
