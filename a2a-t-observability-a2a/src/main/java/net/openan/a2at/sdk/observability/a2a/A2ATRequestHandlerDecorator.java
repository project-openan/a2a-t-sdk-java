package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.AttributeExtractors;
import net.openan.a2at.sdk.observability.EventInfo;
import net.openan.a2at.sdk.observability.ObservabilityLogs;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.PayloadExtractor;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksResult;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.TaskOperation;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.CancelTaskParams;
import org.a2aproject.sdk.spec.DeleteTaskPushNotificationConfigParams;
import org.a2aproject.sdk.spec.EventKind;
import org.a2aproject.sdk.spec.GetTaskPushNotificationConfigParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsResult;
import org.a2aproject.sdk.spec.ListTasksParams;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskIdParams;
import org.a2aproject.sdk.spec.TaskPushNotificationConfig;
import org.a2aproject.sdk.spec.TaskQueryParams;
import org.a2aproject.sdk.spec.TransportProtocol;
import org.a2aproject.sdk.transport.rest.context.RestContextKeys;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * Server-side {@link RequestHandler} decorator mirroring a2a-java 1.5.1 structure: SERVER entry
 * spans per operation with parent extracted from {@link ServerCallContext#getState()} headers,
 * streaming -event/-end observation over the returned {@link Flow.Publisher}, negotiation child
 * spans, entry-span registry (task_id/context_id → record, 2048 FIFO) for the executor decorator
 * and a2at.task.request.duration metrics (side=server).
 */
public final class A2ATRequestHandlerDecorator implements RequestHandler {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");
    public static final String METRIC_TASK_DURATION = "a2at.task.request.duration";

    private static final String METRIC_UNIT = "s";
    private static final String METRIC_TASK_DESCRIPTION = "Duration of a2a-t server task operations";
    private static final String PROP_EXTRACT_REQUEST = "org.a2aproject.sdk.server.extract.request";
    private static final String PROP_EXTRACT_RESPONSE = "org.a2aproject.sdk.server.extract.response";
    private static final String LOG_TASK_REQUEST = "task.request";
    private static final String LOG_TASK_RESPONSE = "task.response";
    private static final String LOG_TASK_STATUS_CHANGED = "task.status_changed";
    private static final String LOG_TASK_ARTIFACT = "task.artifact";
    private static final String LOG_NEGOTIATION_MESSAGE = "negotiation.message";
    private static final String SPAN_SIDE_SERVER = "server";
    private static final String HEADER_STATE_KEY = "headers";

    /** State carrier key holding a W3C traceparent for server entry-span parent continuation. */
    public static final String PARENT_TRACEPARENT_STATE_KEY = "a2at.parent_traceparent";

    private static final String SPAN_SEND_MESSAGE = "SendMessage";
    private static final String SPAN_SEND_STREAMING_MESSAGE = "SendStreamingMessage";
    private static final String SPAN_GET_TASK = "GetTask";
    private static final String SPAN_CANCEL_TASK = "CancelTask";
    private static final String SPAN_LIST_TASKS = "ListTasks";
    private static final String SPAN_CREATE_PUSH = "CreateTaskPushNotificationConfig";
    private static final String SPAN_GET_PUSH = "GetTaskPushNotificationConfig";
    private static final String SPAN_LIST_PUSH = "ListTaskPushNotificationConfigs";
    private static final String SPAN_DELETE_PUSH = "DeleteTaskPushNotificationConfig";
    private static final String SPAN_SUBSCRIBE = "SubscribeToTask";

    private static final int ENTRY_RECORD_CAPACITY = 2048;
    private static final ConcurrentMap<String, EntryRecord> ENTRY_RECORDS = new ConcurrentHashMap<>();
    private static final Queue<Map.Entry<String, EntryRecord>> ENTRY_RECORD_ORDER = new ConcurrentLinkedQueue<>();

    /** Entry-span record published for the executor decorator: live span + its context + ids. */
    record EntryRecord(Span span, SpanContext spanContext, @Nullable String conversationId,
            @Nullable String operationName) {
    }

    private final RequestHandler delegate;
    private final A2ATObservabilityConfig config;

    public A2ATRequestHandlerDecorator(RequestHandler delegate, @Nullable A2ATObservabilityConfig config) {
        while (delegate instanceof A2ATRequestHandlerDecorator d) {
            delegate = d.delegate;
        }
        this.delegate = delegate;
        this.config = config == null ? A2ATObservabilityConfig.fromEnv() : config;
    }

    @Override
    public Task onGetTask(TaskQueryParams params, ServerCallContext context) throws A2AError {
        return runSimple(SPAN_GET_TASK, params, context,
                (p, ctx) -> delegate.onGetTask((TaskQueryParams) p, ctx));
    }

    @Override
    public ListTasksResult onListTasks(ListTasksParams params, ServerCallContext context) throws A2AError {
        return runSimple(SPAN_LIST_TASKS, params, context,
                (p, ctx) -> delegate.onListTasks((ListTasksParams) p, ctx));
    }

    @Override
    public Task onCancelTask(CancelTaskParams params, ServerCallContext context) throws A2AError {
        return runSimple(SPAN_CANCEL_TASK, params, context,
                (p, ctx) -> delegate.onCancelTask((CancelTaskParams) p, ctx));
    }

    @Override
    public EventKind onMessageSend(MessageSendParams params, ServerCallContext context) throws A2AError {
        return runSimple(SPAN_SEND_MESSAGE, params, context,
                (p, ctx) -> delegate.onMessageSend((MessageSendParams) p, ctx));
    }

    @Override
    public Flow.Publisher<StreamingEventKind> onMessageSendStream(MessageSendParams params,
            ServerCallContext context) throws A2AError {
        String conversationId = params.message() != null ? params.message().contextId() : null;
        return observeStreaming(SPAN_SEND_STREAMING_MESSAGE, params, context, conversationId,
                () -> delegate.onMessageSendStream(params, context));
    }

    @Override
    public Flow.Publisher<StreamingEventKind> onSubscribeToTask(TaskIdParams params,
            ServerCallContext context) throws A2AError {
        return observeStreaming(SPAN_SUBSCRIBE, params, context, null,
                () -> delegate.onSubscribeToTask(params, context));
    }

    @Override
    public TaskPushNotificationConfig onCreateTaskPushNotificationConfig(TaskPushNotificationConfig params,
            ServerCallContext context) throws A2AError {
        return runSimple(SPAN_CREATE_PUSH, params, context,
                (p, ctx) -> delegate.onCreateTaskPushNotificationConfig((TaskPushNotificationConfig) p, ctx));
    }

    @Override
    public TaskPushNotificationConfig onGetTaskPushNotificationConfig(GetTaskPushNotificationConfigParams params,
            ServerCallContext context) throws A2AError {
        return runSimple(SPAN_GET_PUSH, params, context,
                (p, ctx) -> delegate.onGetTaskPushNotificationConfig(
                        (GetTaskPushNotificationConfigParams) p, ctx));
    }

    @Override
    public ListTaskPushNotificationConfigsResult onListTaskPushNotificationConfigs(
            ListTaskPushNotificationConfigsParams params, ServerCallContext context) throws A2AError {
        return runSimple(SPAN_LIST_PUSH, params, context,
                (p, ctx) -> delegate.onListTaskPushNotificationConfigs(
                        (ListTaskPushNotificationConfigsParams) p, ctx));
    }

    @Override
    public void onDeleteTaskPushNotificationConfig(DeleteTaskPushNotificationConfigParams params,
            ServerCallContext context) throws A2AError {
        runSimple(SPAN_DELETE_PUSH, params, context, (p, ctx) -> {
            delegate.onDeleteTaskPushNotificationConfig((DeleteTaskPushNotificationConfigParams) p, ctx);
            return p;
        });
    }

    @Override
    public void authorizeTaskAccess(@Nullable String taskId, ServerCallContext context, TaskOperation operation)
            throws A2AError {
        delegate.authorizeTaskAccess(taskId, context, operation);
    }

    private @Nullable Span startEntrySpan(String name, Object params, @Nullable ServerCallContext context) {
        if (!ObservabilityRuntime.isTraceEnabled() || !config.traceEnabled() || !config.enabled()) {
            return null;
        }
        try {
            Map<String, Object> requestAttrs = A2AJavaAttributeExtractors.requestAttributes(name, params);
            if (config.spanFilter() != null && !config.invokeSpanFilter(name, requestAttrs)) {
                return null;
            }
            SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(name)
                    .setSpanKind(SpanKind.SERVER);
            Context caller = resolveParentContext(context);
            if (caller != null) {
                builder.setParent(caller);
            }
            builder.setAttribute(A2AJavaAttributes.OP_OPERATION_NAME, name);
            builder.setAttribute(A2ATAttributes.ATTR_SPAN_SIDE, SPAN_SIDE_SERVER);
            requestAttrs.forEach((key, value) -> setSpanAttribute(builder, key, value));
            if (params instanceof MessageSendParams p && p.message() != null) {
                A2AJavaAttributeExtractors.applyMessageAttributes(builder, p.message());
                applyBusinessAttributes(builder, p.message().metadata());
                applyRegexAttributes(builder, p.message().metadata());
                applyTemplateAttributes(builder, p.message().metadata());
            }
            applyAttributeProvider(builder, name, requestAttrs);
            String transport = transportFromState(context);
            if (transport != null) {
                builder.setAttribute(A2AJavaAttributes.OP_TRANSPORT, transport);
            }
            Span span = builder.startSpan();
            recordEntry(requestAttrs, span, name);
            return span;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to start server entry span {}", name, e);
            return null;
        }
    }

    private <T> T runSimple(String spanName, Object params, ServerCallContext context, HandlerCall<T> call)
            throws A2AError {
        Span entry = startEntrySpan(spanName, params, context);
        long started = System.nanoTime();
        try {
            captureRequestPayload(entry, params);
            T result = call.apply(params, context);
            captureResponse(entry, result, spanName);
            captureResponsePayload(entry, result);
            if (entry != null) {
                entry.setStatus(StatusCode.OK);
            }
            recordMetrics(spanName, started);
            return result;
        } catch (RuntimeException e) {
            if (entry != null) {
                entry.recordException(e);
                entry.setStatus(StatusCode.ERROR, String.valueOf(e.getMessage()));
            }
            recordMetrics(spanName, started);
            throw e;
        } finally {
            if (entry != null) {
                entry.end();
            }
        }
    }

    private Flow.Publisher<StreamingEventKind> observeStreaming(String spanName, Object params,
            ServerCallContext context, @Nullable String conversationId, PublisherCall call)
            throws A2AError {
        Span entry = startEntrySpan(spanName, params, context);
        if (entry != null) {
            captureRequestPayload(entry, params);
            entry.setStatus(StatusCode.OK);
            entry.end();
        }
        SpanContext entryContext = entry == null ? SpanContext.getInvalid() : entry.getSpanContext();
        long started = System.nanoTime();
        Flow.Publisher<StreamingEventKind> publisher;
        try {
            publisher = call.apply();
        } catch (RuntimeException e) {
            new A2ATStreamObserver(ObservabilityRuntime.tracer(), spanName, SpanKind.SERVER, entryContext, null)
                    .endStream(e instanceof CancellationException ? new CancellationException() : e);
            recordMetrics(spanName, started);
            throw e;
        }
        return downstream -> {
            AtomicReference<StreamingEventKind> currentEvent = new AtomicReference<>();
            A2ATStreamObserver observer = new A2ATStreamObserver(ObservabilityRuntime.tracer(),
                    spanName, SpanKind.SERVER, entryContext, eventEnricher(conversationId, currentEvent));
            publisher.subscribe(new ObservedSubscriber(downstream, observer, spanName, started, entryContext,
                    currentEvent));
        };
    }

    private final class ObservedSubscriber implements Flow.Subscriber<StreamingEventKind> {

        private final Flow.Subscriber<? super StreamingEventKind> delegate;
        private final A2ATStreamObserver observer;
        private final String spanName;
        private final long startedNanos;
        private final SpanContext entryContext;
        private final AtomicReference<StreamingEventKind> currentEvent;
        private final AtomicBoolean terminated = new AtomicBoolean(false);

        ObservedSubscriber(Flow.Subscriber<? super StreamingEventKind> delegate, A2ATStreamObserver observer,
                String spanName, long startedNanos, SpanContext entryContext,
                AtomicReference<StreamingEventKind> currentEvent) {
            this.delegate = delegate;
            this.observer = observer;
            this.spanName = spanName;
            this.startedNanos = startedNanos;
            this.entryContext = entryContext;
            this.currentEvent = currentEvent;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(StreamingEventKind event) {
            Span eventSpan = null;
            try {
                if (ObservabilityRuntime.isTraceEnabled() && config.traceEnabled()
                        && config.eventSpanEnabled()
                        && (config.spanFilter() == null || config.invokeSpanFilter(
                                observer.eventSpanName(),
                                A2AJavaAttributeExtractors.eventAttributes(event)))) {
                    currentEvent.set(event);
                    eventSpan = observer.eventSpanBuilder(event).startSpan();
                }
            } catch (RuntimeException e) {
                LOG.warn("a2at: stream event observation failed", e);
            }
            try (var scope = eventSpan == null ? null : eventSpan.makeCurrent()) {
                delegate.onNext(event);
                if (eventSpan != null) {
                    eventSpan.setStatus(StatusCode.OK);
                }
            } catch (RuntimeException e) {
                if (eventSpan != null) {
                    eventSpan.recordException(e);
                    eventSpan.setStatus(StatusCode.ERROR, String.valueOf(e.getMessage()));
                }
                throw e;
            } finally {
                if (eventSpan != null) {
                    eventSpan.end();
                }
            }
            logStreamEvent(A2AJavaAttributeExtractors.classifyEvent(event));
            if (event instanceof Message message && A2AJavaAttributeExtractors.isNegotiationMessage(message)) {
                startNegotiationSpan(spanName, message, entryContext);
            }
        }

        @Override
        public void onError(Throwable error) {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            observer.endStream(error instanceof CancellationException ? new CancellationException() : error);
            recordMetrics(spanName, startedNanos);
            delegate.onError(error);
        }

        @Override
        public void onComplete() {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            observer.endStream(null);
            recordMetrics(spanName, startedNanos);
            delegate.onComplete();
        }
    }

    private void captureResponse(@Nullable Span entry, @Nullable Object result, String spanName) {
        if (entry == null) {
            return;
        }
        try {
            if (result instanceof Message message && A2AJavaAttributeExtractors.isNegotiationMessage(message)) {
                startNegotiationSpan(spanName, message, entry.getSpanContext());
                return;
            }
            applyResponseAttributes(entry, result);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to capture response attributes", e);
        }
    }

    private void applyResponseAttributes(Span entry, @Nullable Object result) {
        if (result instanceof Task task) {
            setIfNotNull(entry, A2AJavaAttributes.OP_TASK_ID, task.id());
            if (task.status() != null && task.status().state() != null) {
                entry.setAttribute(A2AJavaAttributes.OP_STATUS, task.status().state().name());
            }
        } else if (result instanceof TaskPushNotificationConfig pushConfig) {
            setIfNotNull(entry, A2AJavaAttributes.OP_CONFIG_ID, pushConfig.id());
        }
    }

    private void startNegotiationSpan(String operationName, Message message, SpanContext entryContext) {
        if (!ObservabilityRuntime.isTraceEnabled() || !config.traceEnabled()) {
            return;
        }
        String spanName = operationName + A2ATAttributes.NEGOTIATION_SUFFIX;
        if (config.spanFilter() == null || config.invokeSpanFilter(
                spanName, negotiationFilterAttributes(spanName, message))) {
            try {
                SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(spanName).setSpanKind(SpanKind.SERVER);
                builder.setParent(entryContext.isValid()
                        ? Context.root().with(Span.wrap(entryContext))
                        : Context.root());
                builder.setAttribute(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, spanName);
                Map<String, Object> metadata = message.metadata();
                if (metadata != null) {
                    String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
                    if (extension != null) {
                        builder.setAttribute(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
                    }
                    AttributeExtractors.negotiationAttributes(metadata)
                            .forEach((key, value) -> setSpanAttribute(builder, key, value));
                }
                if (message.contextId() != null && !message.contextId().isEmpty()) {
                    builder.setAttribute(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID, message.contextId());
                }
                if (message.taskId() != null && !message.taskId().isEmpty()) {
                    builder.setAttribute(A2ATAttributes.ATTR_TASK_ID, message.taskId());
                }
                Span span = builder.startSpan();
                span.setStatus(StatusCode.OK);
                span.end();
            } catch (RuntimeException e) {
                LOG.warn("a2at: failed to emit negotiation span {}", operationName, e);
            }
        }
        logNegotiationMessage(spanName, message);
    }

    /** Filter snapshot for the negotiation span: operation/extension/negotiation/ids (spec §12.5). */
    private Map<String, Object> negotiationFilterAttributes(String spanName, Message message) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        try {
            attrs.put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, spanName);
            Map<String, Object> metadata = message.metadata();
            if (metadata != null) {
                String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
                if (extension != null) {
                    attrs.put(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
                }
                attrs.putAll(AttributeExtractors.negotiationAttributes(metadata));
            }
            if (message.contextId() != null && !message.contextId().isEmpty()) {
                attrs.put(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID, message.contextId());
            }
            if (message.taskId() != null && !message.taskId().isEmpty()) {
                attrs.put(A2ATAttributes.ATTR_TASK_ID, message.taskId());
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to snapshot negotiation attributes for spanFilter", e);
        }
        return attrs;
    }

    private void logNegotiationMessage(String spanName, Message message) {
        try {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, spanName);
            Map<String, Object> metadata = message.metadata();
            if (metadata != null) {
                Map<String, Object> negotiation = AttributeExtractors.negotiationAttributes(metadata);
                copyIfPresent(negotiation, fields, A2ATAttributes.ATTR_NEGOTIATION_ID);
                copyIfPresent(negotiation, fields, A2ATAttributes.ATTR_NEGOTIATION_ROUND);
                copyIfPresent(negotiation, fields, A2ATAttributes.ATTR_NEGOTIATION_PERFORMATIVE);
            }
            ObservabilityLogs.logEvent(LOG_NEGOTIATION_MESSAGE, Level.INFO, fields, null, config);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to log negotiation message", e);
        }
    }

    private void applyBusinessAttributes(SpanBuilder builder, @Nullable Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        try {
            String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
            if (extension != null) {
                builder.setAttribute(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
            }
            AttributeExtractors.negotiationAttributes(metadata)
                    .forEach((key, value) -> setSpanAttribute(builder, key, value));
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply business attributes", e);
        }
    }

    private void applyRegexAttributes(SpanBuilder builder, @Nullable Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        try {
            AttributeExtractors.regexAttributes(metadata, config)
                    .forEach((key, value) -> setSpanAttribute(builder, key, value));
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply regex attributes", e);
        }
    }

    /** Template uri + negotiation type from message metadata (spec §12.6); absent keys omitted. */
    private void applyTemplateAttributes(SpanBuilder builder, @Nullable Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        try {
            String templateUri = A2AJavaAttributeExtractors.extractTemplateUri(metadata);
            if (templateUri != null) {
                builder.setAttribute(A2ATAttributes.ATTR_TEMPLATE_URI, templateUri);
                String negotiationType = A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(templateUri);
                if (negotiationType != null) {
                    builder.setAttribute(A2ATAttributes.ATTR_NEGOTIATION_TYPE, negotiationType);
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply template attributes", e);
        }
    }

    /** Final request-attribute step: {@code config.attributeProvider} entries appended per key (spec §12.6). */
    private void applyAttributeProvider(SpanBuilder builder, String spanName, Map<String, Object> requestAttrs) {
        try {
            Map<String, Object> extra = config.invokeAttributeProvider(spanName, requestAttrs);
            if (extra != null) {
                extra.forEach((key, value) -> setSpanAttribute(builder, String.valueOf(key), value));
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply attribute provider for span {}", spanName, e);
        }
    }

    private UnaryOperator<SpanBuilder> eventEnricher(@Nullable String conversationId,
            AtomicReference<StreamingEventKind> currentEvent) {
        return builder -> {
            try {
                if (conversationId != null && !conversationId.isEmpty()) {
                    builder.setAttribute(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID, conversationId);
                }
                if (currentEvent.get() instanceof Message message) {
                    Map<String, Object> metadata = message.metadata();
                    if (metadata != null) {
                        String extension = AttributeExtractors.extensionNameFromMetadata(metadata);
                        if (extension != null) {
                            builder.setAttribute(A2ATAttributes.ATTR_EXTENSION_NAME, extension);
                        }
                        AttributeExtractors.negotiationAttributes(metadata)
                                .forEach((key, value) -> setSpanAttribute(builder, key, value));
                        AttributeExtractors.regexAttributes(metadata, config)
                                .forEach((key, value) -> setSpanAttribute(builder, key, value));
                    }
                }
            } catch (RuntimeException e) {
                LOG.warn("a2at: stream event enrichment failed", e);
            }
            return builder;
        };
    }

    private void captureRequestPayload(@Nullable Span entry, Object params) {
        try {
            if (entry == null || (!Boolean.getBoolean(PROP_EXTRACT_REQUEST) && !config.payloadLogEnabled())) {
                return;
            }
            String json = PayloadExtractor.toJson(params);
            if (json == null) {
                return;
            }
            if (Boolean.getBoolean(PROP_EXTRACT_REQUEST)) {
                entry.setAttribute(A2AJavaAttributes.OP_REQUEST, json);
            }
            if (config.payloadLogEnabled()) {
                ObservabilityLogs.logEvent(LOG_TASK_REQUEST, Level.INFO, Map.of(), json, config);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to capture request payload", e);
        }
    }

    private void captureResponsePayload(@Nullable Span entry, @Nullable Object result) {
        try {
            if (entry == null || (!Boolean.getBoolean(PROP_EXTRACT_RESPONSE) && !config.payloadLogEnabled())) {
                return;
            }
            String json = PayloadExtractor.toJson(result);
            if (json == null) {
                return;
            }
            if (Boolean.getBoolean(PROP_EXTRACT_RESPONSE)) {
                entry.setAttribute(A2AJavaAttributes.OP_RESPONSE, json);
            }
            if (config.payloadLogEnabled()) {
                ObservabilityLogs.logEvent(LOG_TASK_RESPONSE, Level.INFO, Map.of(), json, config);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to capture response payload", e);
        }
    }

    private void logStreamEvent(EventInfo info) {
        try {
            if (!A2ATAttributes.EVENT_LOG_KINDS.contains(info.kind())) {
                return;
            }
            String event = "artifact".equals(info.kind()) ? LOG_TASK_ARTIFACT : LOG_TASK_STATUS_CHANGED;
            Map<String, Object> fields = new LinkedHashMap<>();
            if (info.taskId() != null) {
                fields.put("task.id", info.taskId());
            }
            if (info.taskStatus() != null) {
                fields.put("task.status", info.taskStatus());
            }
            if (info.artifactName() != null) {
                fields.put("artifact.name", info.artifactName());
            }
            ObservabilityLogs.logEvent(event, Level.INFO, fields, null, config);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to log stream event", e);
        }
    }

    private void recordMetrics(String operationName, long startedNanos) {
        try {
            if (!ObservabilityRuntime.isMetricEnabled() || !config.metricEnabled()) {
                return;
            }
            double durationSeconds = Math.max(0L, System.nanoTime() - startedNanos) / 1_000_000_000.0;
            Attributes attributes = Attributes.builder()
                    .put(A2ATAttributes.ATTR_GEN_AI_OPERATION_NAME, operationName)
                    .put(A2ATAttributes.ATTR_SPAN_SIDE, SPAN_SIDE_SERVER)
                    .build();
            A2AHistograms.histogram(METRIC_TASK_DURATION, METRIC_UNIT, METRIC_TASK_DESCRIPTION)
                    .record(durationSeconds, attributes);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to record server operation metrics", e);
        }
    }

    private static void recordEntry(Map<String, Object> requestAttrs, Span span, String operationName) {
        try {
            String taskId = requestAttrs.get(A2ATAttributes.ATTR_TASK_ID) instanceof String s ? s : null;
            String contextId = requestAttrs.get(A2ATAttributes.ATTR_GEN_AI_CONVERSATION_ID) instanceof String s ? s : null;
            if (taskId == null && contextId == null) {
                return;
            }
            EntryRecord record = new EntryRecord(span, span.getSpanContext(), contextId, operationName);
            if (taskId != null) {
                recordSpanContext(taskId, record);
            }
            if (contextId != null) {
                recordSpanContext(contextId, record);
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to record entry span", e);
        }
    }

    private static void recordSpanContext(String key, EntryRecord record) {
        ENTRY_RECORDS.put(key, record);
        ENTRY_RECORD_ORDER.add(Map.entry(key, record));
        while (ENTRY_RECORD_ORDER.size() > ENTRY_RECORD_CAPACITY) {
            Map.Entry<String, EntryRecord> oldest = ENTRY_RECORD_ORDER.poll();
            if (oldest == null) {
                break;
            }
            ENTRY_RECORDS.remove(oldest.getKey(), oldest.getValue());
        }
    }

    static @Nullable EntryRecord findRecord(String taskId) {
        return ENTRY_RECORDS.get(taskId);
    }

    static @Nullable EntryRecord findRecord(@Nullable String taskId, @Nullable String contextId) {
        if (taskId != null && !taskId.isEmpty()) {
            EntryRecord hit = ENTRY_RECORDS.get(taskId);
            if (hit != null) {
                return hit;
            }
        }
        if (contextId != null && !contextId.isEmpty()) {
            EntryRecord hit = ENTRY_RECORDS.get(contextId);
            if (hit != null && hit.span().isRecording()) {
                return hit;
            }
        }
        return null;
    }

    private static Map<String, String> headersFromState(@Nullable ServerCallContext context) {
        if (context == null || context.getState() == null) {
            return Map.of();
        }
        try {
            Map<String, Object> state = context.getState();
            Object raw = state.get(RestContextKeys.HEADERS_KEY);
            if (raw == null) {
                for (Map.Entry<String, Object> entry : state.entrySet()) {
                    if (entry.getKey() != null
                            && HEADER_STATE_KEY.equals(entry.getKey().toLowerCase(Locale.ROOT))) {
                        raw = entry.getValue();
                        break;
                    }
                }
            }
            if (!(raw instanceof Map<?, ?> map)) {
                return Map.of();
            }
            Map<String, String> headers = new HashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key && entry.getValue() != null) {
                    headers.put(key, String.valueOf(entry.getValue()));
                }
            }
            return headers;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to extract headers from server call context", e);
            return Map.of();
        }
    }

    /**
     * Four-tier server entry-span parent resolution (spec §12.2): ① state headers → ② state
     * carrier {@code a2at.parent_traceparent} (direct state hit, then nested call-context state
     * maps) → ③ {@code config.parentContextProvider} → ④ ambient (null). Each tier falls through
     * on miss/invalid/exception.
     */
    private @Nullable Context resolveParentContext(@Nullable ServerCallContext context) {
        Context caller = TracePropagation.extract(headersFromState(context));
        if (caller != null) {
            return caller;
        }
        String carrier = parentTraceparentFromState(context);
        if (carrier != null) {
            Context fromCarrier = TracePropagation.contextFromTraceparent(carrier);
            if (fromCarrier != null) {
                return fromCarrier;
            }
        }
        return parentFromProvider(context);
    }

    private static @Nullable String parentTraceparentFromState(@Nullable ServerCallContext context) {
        if (context == null || context.getState() == null) {
            return null;
        }
        try {
            Map<String, Object> state = context.getState();
            String direct = carrierValue(state.get(PARENT_TRACEPARENT_STATE_KEY));
            if (direct != null) {
                return direct;
            }
            for (Map.Entry<String, Object> entry : state.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> nested) {
                    String found = carrierValue(nested.get(PARENT_TRACEPARENT_STATE_KEY));
                    if (found != null) {
                        return found;
                    }
                }
            }
            return null;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to probe parent traceparent from server call context state", e);
            return null;
        }
    }

    private static @Nullable String carrierValue(@Nullable Object raw) {
        return raw instanceof String s && !s.isBlank() ? s : null;
    }

    private @Nullable Context parentFromProvider(@Nullable ServerCallContext context) {
        Function<Object, Object> provider = config.parentContextProvider();
        if (provider == null || context == null) {
            return null;
        }
        try {
            return TracePropagation.coerceParentContext(provider.apply(context));
        } catch (RuntimeException e) {
            LOG.warn("a2at: parentContextProvider failed; falling back to ambient parent", e);
            return null;
        }
    }

    private static @Nullable String transportFromState(@Nullable ServerCallContext context) {
        if (context == null || context.getState() == null) {
            return null;
        }
        try {
            Object raw = context.getState().get(ServerCallContext.TRANSPORT_KEY);
            if (raw instanceof TransportProtocol protocol) {
                return protocol.asString();
            }
            if (raw instanceof String s && !s.isEmpty()) {
                return s;
            }
            return null;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to detect a2a server transport", e);
            return null;
        }
    }

    private static void copyIfPresent(Map<String, Object> source, Map<String, Object> target, String key) {
        if (source.containsKey(key)) {
            target.put(key, source.get(key));
        }
    }

    private static void setIfNotNull(Span span, String key, @Nullable String value) {
        if (value != null) {
            span.setAttribute(key, value);
        }
    }

    private static void setSpanAttribute(SpanBuilder builder, String key, @Nullable Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String s) {
            builder.setAttribute(key, s);
        } else if (value instanceof Integer i) {
            builder.setAttribute(key, (long) i);
        } else if (value instanceof Long l) {
            builder.setAttribute(key, l);
        } else if (value instanceof Boolean b) {
            builder.setAttribute(key, b);
        } else if (value instanceof Double d) {
            builder.setAttribute(key, d);
        } else {
            builder.setAttribute(key, String.valueOf(value));
        }
    }

    @FunctionalInterface
    private interface HandlerCall<T> {
        T apply(Object params, ServerCallContext context) throws A2AError;
    }

    @FunctionalInterface
    private interface PublisherCall {
        Flow.Publisher<StreamingEventKind> apply() throws A2AError;
    }
}
