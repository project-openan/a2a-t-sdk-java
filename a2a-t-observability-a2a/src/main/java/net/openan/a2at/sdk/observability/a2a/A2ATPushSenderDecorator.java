package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.util.LinkedHashMap;
import java.util.Map;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.ObservabilityLogs;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import org.a2aproject.sdk.server.tasks.PushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.PushNotificationSender;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsResult;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskPushNotificationConfig;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * Server push {@link PushNotificationSender} decorator mirroring a2a-java 1.5.1 extras semantics:
 * CLIENT {@code SendPushNotification} span (event kind, ids from task-or-event, sys-prop-gated
 * response payload) plus the a2at extension URL and config id attributes resolved from
 * {@link PushNotificationConfigStore} (query failure → attributes omitted). Around the delegate
 * send call the task id is exposed to {@link A2ATPropagatingHttpClient#TASK_ID_HOLDER} so a wired
 * propagating client can inject {@code a2at-task-id}; the holder is always cleared afterwards.
 * Delegate failure (false or throw) → {@code error.type=delivery_failed} + ERROR; boolean
 * passthrough; {@code notification.push} log; all instrumentation guarded with a WARN.
 */
public final class A2ATPushSenderDecorator implements PushNotificationSender {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");
    private static final String SPAN_SEND_PUSH_NOTIFICATION = "SendPushNotification";
    private static final String ATTR_PUSH_EVENT_KIND = "gen_ai.agent.a2a.push_notification.event_kind";
    private static final String PROP_EXTRACT_RESPONSE = "org.a2aproject.sdk.server.extract.response";
    private static final String LOG_NOTIFICATION_PUSH = "notification.push";
    private static final String DELIVERY_FAILED_MESSAGE = "One or more push notification deliveries failed";

    private final PushNotificationSender delegate;
    private final @Nullable PushNotificationConfigStore store;
    private final A2ATObservabilityConfig config;

    public A2ATPushSenderDecorator(PushNotificationSender delegate, @Nullable PushNotificationConfigStore store,
            @Nullable A2ATObservabilityConfig config) {
        while (delegate instanceof A2ATPushSenderDecorator d) {
            delegate = d.delegate;
        }
        this.delegate = delegate;
        this.store = store;
        this.config = config == null ? A2ATObservabilityConfig.fromEnv() : config;
    }

    @Override
    public boolean sendNotification(StreamingEventKind event, @Nullable Task task) {
        if (!ObservabilityRuntime.isTraceEnabled() || !config.traceEnabled() || !config.enabled()) {
            return delegate.sendNotification(event, task);
        }
        EventIds ids = extractIds(event, task);
        Span span = startPushSpan(event, task, ids);
        if (span == null) {
            return delegate.sendNotification(event, task);
        }
        boolean delivered;
        try (var scope = openScope(span)) {
            String taskId = ids.taskId();
            if (taskId != null) {
                A2ATPropagatingHttpClient.TASK_ID_HOLDER.set(taskId);
            }
            try {
                delivered = delegate.sendNotification(event, task);
            } finally {
                A2ATPropagatingHttpClient.TASK_ID_HOLDER.remove();
            }
            if (delivered) {
                span.setStatus(StatusCode.OK);
            } else {
                markDeliveryFailed(span);
            }
        } catch (RuntimeException e) {
            span.recordException(e);
            markDeliveryFailed(span);
            throw e;
        } finally {
            span.end();
        }
        logNotificationPush(task, event);
        return delivered;
    }

    private @Nullable Span startPushSpan(StreamingEventKind event, @Nullable Task task, EventIds ids) {
        try {
            SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(SPAN_SEND_PUSH_NOTIFICATION)
                    .setSpanKind(SpanKind.CLIENT)
                    .setAttribute(A2AJavaAttributes.OP_OPERATION_NAME, SPAN_SEND_PUSH_NOTIFICATION)
                    .setAttribute(ATTR_PUSH_EVENT_KIND, event.getClass().getSimpleName());
            if (ids.taskId() != null) {
                builder.setAttribute(A2AJavaAttributes.OP_TASK_ID, ids.taskId());
            }
            if (ids.contextId() != null) {
                builder.setAttribute(A2AJavaAttributes.OP_CONTEXT_ID, ids.contextId());
            }
            if (Boolean.getBoolean(PROP_EXTRACT_RESPONSE) || config.payloadLogEnabled()) {
                builder.setAttribute(A2AJavaAttributes.OP_RESPONSE, String.valueOf(event));
            }
            PushInfo info = pushInfo(ids.taskId());
            if (info != null) {
                if (info.url() != null) {
                    builder.setAttribute(A2ATAttributes.ATTR_PUSH_NOTIFICATION_URL, info.url());
                }
                if (info.configId() != null) {
                    builder.setAttribute(A2AJavaAttributes.OP_CONFIG_ID, info.configId());
                }
            }
            return builder.startSpan();
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to start push notification span", e);
            return null;
        }
    }

    private static EventIds extractIds(StreamingEventKind event, @Nullable Task task) {
        if (task != null) {
            return new EventIds(task.id(), task.contextId());
        }
        if (event instanceof Task eventTask) {
            return new EventIds(eventTask.id(), eventTask.contextId());
        }
        if (event instanceof Message message) {
            return new EventIds(message.taskId(), message.contextId());
        }
        if (event instanceof TaskStatusUpdateEvent statusUpdate) {
            return new EventIds(statusUpdate.taskId(), statusUpdate.contextId());
        }
        if (event instanceof TaskArtifactUpdateEvent artifactUpdate) {
            return new EventIds(artifactUpdate.taskId(), artifactUpdate.contextId());
        }
        return new EventIds(null, null);
    }

    private @Nullable PushInfo pushInfo(@Nullable String taskId) {
        if (store == null || taskId == null || taskId.isEmpty()) {
            return null;
        }
        try {
            ListTaskPushNotificationConfigsResult result =
                    store.getInfo(new ListTaskPushNotificationConfigsParams(taskId));
            if (result == null || result.configs() == null) {
                return null;
            }
            String url = null;
            String configId = null;
            for (TaskPushNotificationConfig config : result.configs()) {
                if (config == null) {
                    continue;
                }
                if (url == null && config.url() != null && !config.url().isEmpty()) {
                    url = config.url();
                }
                if (configId == null && config.id() != null && !config.id().isEmpty()) {
                    configId = config.id();
                }
            }
            return url == null && configId == null ? null : new PushInfo(url, configId);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to resolve push notification config for task {}", taskId, e);
            return null;
        }
    }

    record PushInfo(@Nullable String url, @Nullable String configId) {
    }

    private static void markDeliveryFailed(Span span) {
        span.setAttribute(A2AJavaAttributes.OP_ERROR_TYPE, A2AJavaAttributes.OP_ERROR_DELIVERY_FAILED);
        span.setStatus(StatusCode.ERROR, DELIVERY_FAILED_MESSAGE);
    }

    private void logNotificationPush(@Nullable Task task, StreamingEventKind event) {
        try {
            Map<String, Object> fields = new LinkedHashMap<>();
            if (task != null && task.id() != null) {
                fields.put("task.id", task.id());
            }
            if (event != null) {
                fields.put("streaming.event.kind", event.kind());
            }
            ObservabilityLogs.logEvent(LOG_NOTIFICATION_PUSH, Level.INFO, fields, null, config);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to log notification.push event", e);
        }
    }

    private static @Nullable Scope openScope(Span span) {
        try {
            return span.makeCurrent();
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to activate push notification span", e);
            return null;
        }
    }

    record EventIds(@Nullable String taskId, @Nullable String contextId) {
    }
}
