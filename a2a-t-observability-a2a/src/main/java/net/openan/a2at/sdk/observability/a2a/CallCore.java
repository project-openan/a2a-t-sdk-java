package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.StatusCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.AttributeExtractors;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared client-protocol-call core: one standard for the client transport decorator and the
 * manual a2atClientCall API (spec §12.1) — field writing / M1 status semantics / dual duration
 * metrics / traceparent injection. Every member swallows failures with a WARN: observability
 * must never break business flow.
 */
public final class CallCore {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");

    public static final String METRIC_GEN_AI_DURATION = "gen_ai.client.operation.duration";
    public static final String METRIC_TASK_DURATION = "a2at.task.request.duration";

    private static final String METRIC_UNIT = "s";
    private static final String METRIC_GEN_AI_DESCRIPTION = "Duration of A2A client operations";
    private static final String METRIC_TASK_DESCRIPTION = "Duration of a2a-t client task operations";
    private static final String SPAN_SIDE_CLIENT = "client";
    private static final String CANCELLED = "cancelled";

    private CallCore() {}

    /**
     * Normalized fields of one client protocol call (spec §12.1 parity table): the decorator
     * extracts them from the request; the manual API receives them as parameters. {@code config}
     * feeds regex business-attribute extraction (task.type / notification.topic /
     * authorization.policy.operation.type with DEFAULT_* fallback).
     */
    public record ClientCallFields(
            String operation,
            @Nullable String taskId,
            @Nullable String contextId,
            @Nullable String messageId,
            @Nullable String role,
            @Nullable List<String> extensions,
            @Nullable Long partsCount,
            @Nullable String transport,
            @Nullable Map<String, Object> messageMetadata,
            @Nullable A2ATObservabilityConfig config) {
    }

    /**
     * Writes the entry-span attribute set with full parity (spec §12.1): {@code gen_ai.operation.name}
     * + {@code gen_ai.agent.a2a.operation.name}; task id / context id dual-written
     * ({@code gen_ai.agent.a2at.task.id} + {@code gen_ai.agent.a2a.task_id},
     * {@code gen_ai.conversation.id} + {@code gen_ai.agent.a2a.context_id}); message id / role /
     * extensions (joined) / parts number / transport single-form; metadata-derived
     * extension.name / negotiation / regex business attributes; {@code extra} per key. Absent
     * (null/blank) fields are omitted.
     */
    public static void writeClientCallAttributes(SpanBuilder span, ClientCallFields fields,
            @Nullable Map<String, Object> extra) {
        try {
            clientCallAttributeSnapshot(fields, extra)
                    .forEach((key, value) -> setAttribute(span, key, value));
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to write client call attributes", e);
        }
    }

    /**
     * Map-shaped mirror of {@link #writeClientCallAttributes} with identical keys and values;
     * feeds the spanFilter attribute snapshot for the manual client call (spec §12.1/§12.5).
     * Extraction failures WARN and return the attributes gathered so far (incremental semantics).
     */
    public static Map<String, Object> clientCallAttributeSnapshot(ClientCallFields fields,
            @Nullable Map<String, Object> extra) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        try {
            attrs.put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, fields.operation());
            attrs.put(A2AJavaAttributes.OP_OPERATION_NAME, fields.operation());
            if (hasText(fields.taskId())) {
                attrs.put(A2AJavaAttributes.OP_TASK_ID, fields.taskId());
                attrs.put(A2ATAttributes.ATTR_TASK_ID, fields.taskId());
            }
            if (hasText(fields.contextId())) {
                attrs.put(A2AJavaAttributes.OP_CONTEXT_ID, fields.contextId());
                attrs.put(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID, fields.contextId());
            }
            if (hasText(fields.messageId())) {
                attrs.put(A2AJavaAttributes.OP_MESSAGE_ID, fields.messageId());
            }
            if (hasText(fields.role())) {
                attrs.put(A2AJavaAttributes.OP_ROLE, fields.role());
            }
            if (fields.extensions() != null && !fields.extensions().isEmpty()) {
                attrs.put(A2AJavaAttributes.OP_EXTENSIONS, fields.extensions().stream()
                        .map(String::valueOf).collect(Collectors.joining(",")));
            }
            if (fields.partsCount() != null) {
                attrs.put(A2AJavaAttributes.OP_PARTS_NUMBER, fields.partsCount());
            }
            if (hasText(fields.transport())) {
                attrs.put(A2AJavaAttributes.OP_TRANSPORT, fields.transport());
            }
            Map<String, Object> metadata = fields.messageMetadata();
            if (metadata != null && !metadata.isEmpty()) {
                String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
                if (extension != null) {
                    attrs.put(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
                }
                attrs.putAll(AttributeExtractors.negotiationAttributes(metadata));
                if (fields.config() != null) {
                    attrs.putAll(AttributeExtractors.regexAttributes(metadata, fields.config()));
                }
            }
            if (extra != null) {
                attrs.putAll(extra);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to snapshot client call attributes", e);
        }
        return attrs;
    }

    /**
     * M1 status semantics: {@link CancellationException} → ERROR {@code "cancelled"}; any other
     * error → recordException + ERROR + message; {@code null} → OK. Java has no GeneratorExit:
     * the consumer-abort path (Python GeneratorExit → UNSET) is expressed by the caller passing
     * {@code null} for a successful/normal-close call.
     */
    public static void setCallStatus(Span span, @Nullable Throwable error) {
        try {
            if (error instanceof CancellationException) {
                span.setStatus(StatusCode.ERROR, CANCELLED);
            } else if (error != null) {
                span.recordException(error);
                span.setStatus(StatusCode.ERROR, String.valueOf(error.getMessage()));
            } else {
                span.setStatus(StatusCode.OK);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to set call status", e);
        }
    }

    /** Dual duration metrics in seconds: gen_ai.client.operation.duration + a2at.task.request.duration. */
    public static void recordClientCallMetrics(String method, long startedNanos, A2ATObservabilityConfig config) {
        try {
            if (!ObservabilityRuntime.isMetricEnabled() || !config.metricEnabled()) {
                return;
            }
            double durationSeconds = Math.max(0L, System.nanoTime() - startedNanos) / 1_000_000_000.0;
            Attributes attributes = Attributes.builder()
                    .put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, method)
                    .put(A2ATAttributes.ATTR_SPAN_SIDE, SPAN_SIDE_CLIENT)
                    .build();
            A2AHistograms.histogram(METRIC_GEN_AI_DURATION, METRIC_UNIT, METRIC_GEN_AI_DESCRIPTION)
                    .record(durationSeconds, attributes);
            A2AHistograms.histogram(METRIC_TASK_DURATION, METRIC_UNIT, METRIC_TASK_DESCRIPTION)
                    .record(durationSeconds, attributes);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to record client operation metrics", e);
        }
    }

    /**
     * Injects the span's own traceparent into {@code headers} in place: traceparent only, never
     * overwrites an existing entry; invalid span or observability disabled leaves headers as-is.
     */
    public static void injectTraceparentFromSpan(Map<String, String> headers, @Nullable Span span) {
        if (headers == null || span == null || !ObservabilityRuntime.isEnabled()) {
            return;
        }
        try {
            String traceparent = TracePropagation.traceparentFromSpanContext(span.getSpanContext());
            if (traceparent != null && !headers.containsKey(TracePropagation.TRACEPARENT_HEADER)) {
                headers.put(TracePropagation.TRACEPARENT_HEADER, traceparent);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to inject traceparent", e);
        }
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isEmpty();
    }

    private static void setAttribute(SpanBuilder span, String key, @Nullable Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String s) {
            span.setAttribute(key, s);
        } else if (value instanceof Integer i) {
            span.setAttribute(key, (long) i);
        } else if (value instanceof Long l) {
            span.setAttribute(key, l);
        } else if (value instanceof Boolean b) {
            span.setAttribute(key, b);
        } else if (value instanceof Double d) {
            span.setAttribute(key, d);
        } else {
            span.setAttribute(key, String.valueOf(value));
        }
    }
}
