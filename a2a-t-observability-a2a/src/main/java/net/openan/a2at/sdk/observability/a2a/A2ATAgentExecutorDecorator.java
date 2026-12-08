package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.tasks.AgentEmitter;
import org.a2aproject.sdk.spec.A2AError;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Business-side {@link AgentExecutor} wrapper: re-activates the SERVER entry span recorded by
 * {@link A2ATRequestHandlerDecorator} (registry hit, contextId fallback recording-gated) so
 * business code sees the entry span as current; ended hits degrade to a plain delegate call;
 * registry misses get a defensive INTERNAL {@code a2at.server.execute} span. All instrumentation
 * is guarded (failure → plain delegate call with a WARN); cancel is forwarded bare.
 */
public final class A2ATAgentExecutorDecorator implements AgentExecutor {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");
    private static final String SPAN_DEFENSIVE_EXECUTE = "a2at.server.execute";

    private final AgentExecutor delegate;
    private final A2ATObservabilityConfig config;

    public A2ATAgentExecutorDecorator(AgentExecutor delegate, @Nullable A2ATObservabilityConfig config) {
        while (delegate instanceof A2ATAgentExecutorDecorator d) {
            delegate = d.delegate;
        }
        this.delegate = delegate;
        this.config = config == null ? A2ATObservabilityConfig.fromEnv() : config;
    }

    @Override
    public void execute(RequestContext context, AgentEmitter emitter) throws A2AError {
        if (!ObservabilityRuntime.isTraceEnabled() || !config.traceEnabled() || !config.enabled()) {
            delegate.execute(context, emitter);
            return;
        }
        Span entrySpan = findEntrySpan(context);
        if (entrySpan != null) {
            if (!entrySpan.isRecording()) {
                delegate.execute(context, emitter);
                return;
            }
            try (var scope = openScope(entrySpan)) {
                delegate.execute(context, emitter);
            }
            return;
        }
        runDefensiveSpan(context, emitter);
    }

    @Override
    public void cancel(RequestContext context, AgentEmitter emitter) throws A2AError {
        delegate.cancel(context, emitter);
    }

    private @Nullable Span findEntrySpan(RequestContext context) {
        try {
            A2ATRequestHandlerDecorator.EntryRecord record =
                    A2ATRequestHandlerDecorator.findRecord(context.getTaskId(), context.getContextId());
            return record == null ? null : record.span();
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to look up server entry span for executor", e);
            return null;
        }
    }

    private void runDefensiveSpan(RequestContext context, AgentEmitter emitter) throws A2AError {
        Span span = startDefensiveSpan(context);
        if (span == null) {
            delegate.execute(context, emitter);
            return;
        }
        try (var scope = openScope(span)) {
            delegate.execute(context, emitter);
            span.setStatus(StatusCode.OK);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, String.valueOf(e.getMessage()));
            throw e;
        } finally {
            span.end();
        }
    }

    private @Nullable Span startDefensiveSpan(RequestContext context) {
        try {
            SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(SPAN_DEFENSIVE_EXECUTE)
                    .setSpanKind(SpanKind.INTERNAL)
                    .setAttribute(A2AJavaAttributes.OP_OPERATION_NAME, SPAN_DEFENSIVE_EXECUTE);
            setIfNotNull(builder, A2AJavaAttributes.OP_TASK_ID, context.getTaskId());
            setIfNotNull(builder, A2AJavaAttributes.OP_CONTEXT_ID, context.getContextId());
            return builder.startSpan();
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to start defensive executor span", e);
            return null;
        }
    }

    private static @Nullable Scope openScope(Span span) {
        try {
            return span.makeCurrent();
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to activate span for executor delegation", e);
            return null;
        }
    }

    private static void setIfNotNull(SpanBuilder builder, String key, @Nullable String value) {
        if (value != null) {
            builder.setAttribute(key, value);
        }
    }
}
