package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.AttributeExtractors;
import net.openan.a2at.sdk.observability.EventInfo;
import org.a2aproject.sdk.spec.CancelTaskParams;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskIdParams;
import org.a2aproject.sdk.spec.TaskQueryParams;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Typed attribute extractors over a2a-java 1.5.1 spec objects (classify/apply/request helpers).
 * Protocol keys come from {@link A2AJavaAttributes}; cross-cutting keys from core
 * {@link A2ATAttributes}. Every extraction absorbs failures with a WARN, mirroring core conventions.
 */
public final class A2AJavaAttributeExtractors {

    private static final Logger LOG = LoggerFactory.getLogger(A2AJavaAttributeExtractors.class);

    private static final String KIND_STATUS = "status";
    private static final String KIND_ARTIFACT = "artifact";
    private static final String KIND_MESSAGE = "message";
    private static final String KIND_TASK = "task";

    /** Mirrors TaskState terminal performatives; keep in sync with A2ATAttributes.EVENT_LOG_KINDS. */
    private static final Set<String> TERMINAL_STATE_NAMES =
            Set.of("TASK_STATE_COMPLETED", "TASK_STATE_CANCELED", "TASK_STATE_FAILED", "TASK_STATE_REJECTED");

    private static final String TRANSPORT_GRPC = "grpc";
    private static final String TRANSPORT_HTTP_JSON = "http_json";

    private static final String TEMPLATE_URI_KEY = "templateUri";
    private static final String TEMPLATE_URI_KEY_SUFFIX = "templateuri";
    private static final String NEGOTIATION_TYPE_INFORMATION = "INFORMATION";
    private static final String NEGOTIATION_TYPE_TARGET = "TARGET";
    private static final String NEGOTIATION_TYPE_FEASIBILITY = "FEASIBILITY";

    private A2AJavaAttributeExtractors() {}

    /** Classifies one streaming event; unknown/null inputs yield {@link EventInfo#UNKNOWN}. */
    public static EventInfo classifyEvent(@Nullable StreamingEventKind event) {
        if (event == null) {
            return EventInfo.UNKNOWN;
        }
        try {
            if (event instanceof TaskStatusUpdateEvent statusUpdate) {
                TaskState state = statusUpdate.status() != null ? statusUpdate.status().state() : null;
                String stateName = state != null ? state.name() : null;
                boolean terminal = (stateName != null && TERMINAL_STATE_NAMES.contains(stateName))
                        || statusUpdate.isFinal();
                String kind = KIND_STATUS;
                String taskStatus = null;
                if (stateName != null) {
                    String normalized = AttributeExtractors.normalizeTaskStateName(stateName);
                    if (normalized != null) {
                        taskStatus = normalized;
                        if (terminal) {
                            kind = normalized;
                        }
                    }
                }
                return new EventInfo(kind, statusUpdate.taskId(), taskStatus, statusUpdate.isFinal(), terminal, null, null);
            }
            if (event instanceof TaskArtifactUpdateEvent artifactUpdate) {
                String artifactName = artifactUpdate.artifact() != null ? artifactUpdate.artifact().name() : null;
                return new EventInfo(KIND_ARTIFACT, artifactUpdate.taskId(), null, false, false, null, artifactName);
            }
            if (event instanceof Message message) {
                return new EventInfo(KIND_MESSAGE, message.taskId(), null, false, false, message.metadata(), null);
            }
            if (event instanceof Task task) {
                TaskState state = task.status() != null ? task.status().state() : null;
                String taskStatus = state != null ? AttributeExtractors.normalizeTaskStateName(state.name()) : null;
                return new EventInfo(KIND_TASK, task.id(), taskStatus, false, false, null, null);
            }
            return EventInfo.UNKNOWN;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to classify a2a streaming event", e);
            return EventInfo.UNKNOWN;
        }
    }

    /**
     * Request-scoped span attributes: always {@code gen_ai.operation.name}; per-params type adds
     * conversation/task/extension/negotiation (message sends) or task id (task lookup/cancel/reset).
     * Unknown params types fall back to the operation name only.
     */
    public static Map<String, Object> requestAttributes(@Nullable String operationName, @Nullable Object params) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        try {
            if (operationName != null && !operationName.isEmpty()) {
                attrs.put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, operationName);
            }
            if (params instanceof MessageSendParams sendParams) {
                Message message = sendParams.message();
                if (message != null) {
                    Map<String, Object> metadata = message.metadata();
                    if (metadata != null) {
                        String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
                        if (extension != null) {
                            attrs.put(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
                        }
                        attrs.putAll(AttributeExtractors.negotiationAttributes(metadata));
                    }
                    if (message.taskId() != null && !message.taskId().isEmpty()) {
                        attrs.put(A2ATAttributes.ATTR_TASK_ID, message.taskId());
                    }
                    if (message.contextId() != null && !message.contextId().isEmpty()) {
                        attrs.put(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID, message.contextId());
                    }
                }
            } else if (params instanceof TaskQueryParams queryParams && queryParams.id() != null) {
                attrs.put(A2ATAttributes.ATTR_TASK_ID, queryParams.id());
            } else if (params instanceof CancelTaskParams cancelParams && cancelParams.id() != null) {
                attrs.put(A2ATAttributes.ATTR_TASK_ID, cancelParams.id());
            } else if (params instanceof TaskIdParams taskIdParams && taskIdParams.id() != null) {
                attrs.put(A2ATAttributes.ATTR_TASK_ID, taskIdParams.id());
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to extract a2a request attributes", e);
        }
        return attrs;
    }

    /**
     * Applies message attributes uniformly on both sides (spec v1.2 §12.6): context_id/task_id/
     * extensions/parts.number/message_id/role — server entry spans gained message_id/role to
     * match a2a-java 1.5.1 extras server decorator. The {@code gen_ai.agent.a2at.task.id} key is
     * never written here — it is owned by the business-enhancement channel.
     */
    public static void applyMessageAttributes(SpanBuilder span, @Nullable Message message) {
        if (span == null || message == null) {
            return;
        }
        try {
            setIfNotNull(span, A2AJavaAttributes.OP_CONTEXT_ID, message.contextId());
            setIfNotNull(span, A2AJavaAttributes.OP_TASK_ID, message.taskId());
            List<String> extensions = message.extensions();
            if (extensions != null && !extensions.isEmpty()) {
                span.setAttribute(AttributeKey.stringArrayKey(A2AJavaAttributes.OP_EXTENSIONS), extensions);
            }
            List<?> parts = message.parts();
            if (parts != null) {
                span.setAttribute(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER), (long) parts.size());
            }
            setIfNotNull(span, A2AJavaAttributes.OP_MESSAGE_ID, message.messageId());
            if (message.role() != null) {
                span.setAttribute(A2AJavaAttributes.OP_ROLE, message.role().name());
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply a2a message attributes", e);
        }
    }

    /**
     * Template URI from message metadata (spec §12.6): the exact {@code templateUri} key first,
     * then any key whose lowercase form ends with {@code templateuri}; empty/non-string values
     * rejected; {@code null} when absent.
     */
    public static @Nullable String extractTemplateUri(@Nullable Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        try {
            Object exact = metadata.get(TEMPLATE_URI_KEY);
            if (exact instanceof String s && !s.isEmpty()) {
                return s;
            }
            for (Map.Entry<String, Object> entry : metadata.entrySet()) {
                if (entry.getKey() == null || !(entry.getValue() instanceof String s) || s.isEmpty()) {
                    continue;
                }
                if (entry.getKey().toLowerCase(Locale.ROOT).endsWith(TEMPLATE_URI_KEY_SUFFIX)) {
                    return s;
                }
            }
            return null;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to extract template uri from metadata", e);
            return null;
        }
    }

    /**
     * Negotiation type derived from a templateUri segment (spec §12.6): {@code
     * information-negotiation} → INFORMATION, {@code target-negotiation} → TARGET,
     * {@code feasibility-negotiation} → FEASIBILITY (case-insensitive); else {@code null}.
     */
    public static @Nullable String negotiationTypeFromTemplateUri(@Nullable String uri) {
        if (uri == null) {
            return null;
        }
        try {
            String lower = uri.toLowerCase(Locale.ROOT);
            if (lower.contains("information-negotiation")) {
                return NEGOTIATION_TYPE_INFORMATION;
            }
            if (lower.contains("target-negotiation")) {
                return NEGOTIATION_TYPE_TARGET;
            }
            if (lower.contains("feasibility-negotiation")) {
                return NEGOTIATION_TYPE_FEASIBILITY;
            }
            return null;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to derive negotiation type from template uri", e);
            return null;
        }
    }

    /** Mirrors extras {@code StreamingEventAttributes.apply}: kind + per-type task id/state, our keys. */
    public static void applyEventAttributes(SpanBuilder span, @Nullable StreamingEventKind event) {
        if (span == null || event == null) {
            return;
        }
        try {
            eventAttributes(event).forEach((key, value) -> span.setAttribute(key, String.valueOf(value)));
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply a2a event attributes", e);
        }
    }

    /**
     * Map-shaped mirror of {@link #applyEventAttributes}: {@code gen_ai.agent.a2a.streaming.event}
     * kind plus per-type task id / status state keys. Feeds the spanFilter attribute snapshot for
     * {@code -event} span gating (spec §12.5).
     */
    public static Map<String, Object> eventAttributes(@Nullable StreamingEventKind event) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (event == null) {
            return attrs;
        }
        try {
            attrs.put(A2AJavaAttributes.OP_STREAMING_EVENT, event.kind());
            switch (event.kind()) {
                case "statusUpdate" -> {
                    if (event instanceof TaskStatusUpdateEvent statusUpdate) {
                        TaskState state = statusUpdate.status() != null ? statusUpdate.status().state() : null;
                        if (state != null) {
                            attrs.put(A2AJavaAttributes.OP_TASK_STATUS_STATE, state.name());
                        }
                        setIfPresent(attrs, A2AJavaAttributes.OP_TASK_ID, statusUpdate.taskId());
                    }
                }
                case "task" -> {
                    if (event instanceof Task task) {
                        TaskState state = task.status() != null ? task.status().state() : null;
                        if (state != null) {
                            attrs.put(A2AJavaAttributes.OP_TASK_STATUS_STATE, state.name());
                        }
                        setIfPresent(attrs, A2AJavaAttributes.OP_TASK_ID, task.id());
                    }
                }
                case "artifactUpdate" -> {
                    if (event instanceof TaskArtifactUpdateEvent artifactUpdate) {
                        setIfPresent(attrs, A2AJavaAttributes.OP_TASK_ID, artifactUpdate.taskId());
                    }
                }
                case "message" -> {
                    if (event instanceof Message message) {
                        setIfPresent(attrs, A2AJavaAttributes.OP_TASK_ID, message.taskId());
                    }
                }
                default -> { }
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to extract a2a event attributes", e);
        }
        return attrs;
    }

    private static void setIfPresent(Map<String, Object> attrs, String key, @Nullable String value) {
        if (value != null) {
            attrs.put(key, value);
        }
    }

    /** Transport hint from a transport instance's class name or string form; null when unrecognizable. */
    public static @Nullable String transportOf(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        try {
            String simpleName = value.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String stringForm = String.valueOf(value).toLowerCase(Locale.ROOT);
            if (simpleName.contains("grpc") || stringForm.contains("grpc")) {
                return TRANSPORT_GRPC;
            }
            if (containsHttpJsonMarker(simpleName) || containsHttpJsonMarker(stringForm)) {
                return TRANSPORT_HTTP_JSON;
            }
            return null;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to detect a2a transport", e);
            return null;
        }
    }

    /** Negotiation-T check on the message's extension metadata; delegates to core extractors. */
    public static boolean isNegotiationMessage(@Nullable Message message) {
        if (message == null) {
            return false;
        }
        try {
            Map<String, Object> metadata = message.metadata();
            return metadata != null && AttributeExtractors.isNegotiationMessage(metadata);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to check a2a negotiation message", e);
            return false;
        }
    }

    private static boolean containsHttpJsonMarker(String value) {
        return value.contains("http") || value.contains("rest") || value.contains("jsonrpc");
    }

    private static void setIfNotNull(SpanBuilder span, String key, @Nullable String value) {
        if (value != null) {
            span.setAttribute(key, value);
        }
    }
}
