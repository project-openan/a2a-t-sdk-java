package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.openan.a2at.sdk.observability.A2ATAttributes;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.AttributeExtractors;
import net.openan.a2at.sdk.observability.EventInfo;
import net.openan.a2at.sdk.observability.LlmUsageStash;
import net.openan.a2at.sdk.observability.LlmUsageStashHolder;
import net.openan.a2at.sdk.observability.ObservabilityLogs;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.PayloadExtractor;
import net.openan.a2at.sdk.observability.TracePropagation;
import net.openan.a2at.sdk.observability.a2a.CallCore.ClientCallFields;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksResult;
import org.a2aproject.sdk.spec.A2AClientException;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.CancelTaskParams;
import org.a2aproject.sdk.spec.DeleteTaskPushNotificationConfigParams;
import org.a2aproject.sdk.spec.EventKind;
import org.a2aproject.sdk.spec.GetExtendedAgentCardParams;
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
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * Client-side {@link ClientTransport} decorator mirroring a2a-java 1.5.1 structure: CLIENT entry
 * spans per operation, streaming -event/-end observation with terminal stop, negotiation child
 * spans, W3C traceparent propagation, usage stash drain and dual duration metrics.
 */
public final class A2ATClientTransportDecorator implements ClientTransport {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");
    public static final String METRIC_GEN_AI_DURATION = CallCore.METRIC_GEN_AI_DURATION;
    public static final String METRIC_TASK_DURATION = CallCore.METRIC_TASK_DURATION;

    private static final String PROP_EXTRACT_REQUEST = "org.a2aproject.sdk.server.extract.request";
    private static final String PROP_EXTRACT_RESPONSE = "org.a2aproject.sdk.server.extract.response";
    private static final String LOG_TASK_REQUEST = "task.request";
    private static final String LOG_TASK_RESPONSE = "task.response";
    private static final String LOG_TASK_STATUS_CHANGED = "task.status_changed";
    private static final String LOG_TASK_ARTIFACT = "task.artifact";
    private static final String LOG_NEGOTIATION_MESSAGE = "negotiation.message";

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
    private static final String SPAN_EXTENDED_CARD = "GetExtendedAgentCard";

    private final ClientTransport delegate;
    private final A2ATObservabilityConfig config;

    public A2ATClientTransportDecorator(ClientTransport delegate, @Nullable A2ATObservabilityConfig config) {
        while (delegate instanceof A2ATClientTransportDecorator d) {
            delegate = d.delegate;
        }
        this.delegate = delegate;
        this.config = config == null ? A2ATObservabilityConfig.fromEnv() : config;
    }

    @Override
    public EventKind sendMessage(MessageSendParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_SEND_MESSAGE, params, context,
                (p, ctx) -> delegate.sendMessage((MessageSendParams) p, ctx));
    }

    @Override
    public void sendMessageStreaming(MessageSendParams params, Consumer<StreamingEventKind> onEvent,
            Consumer<Throwable> onError, @Nullable ClientCallContext context) throws A2AClientException {
        String conversationId = params.message() != null ? params.message().contextId() : null;
        runStreaming(SPAN_SEND_STREAMING_MESSAGE, params, context, conversationId, onEvent, onError,
                (outbound, observed, observedError) ->
                        delegate.sendMessageStreaming(params, observed, observedError, outbound));
    }

    @Override
    public Task getTask(TaskQueryParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_GET_TASK, params, context,
                (p, ctx) -> delegate.getTask((TaskQueryParams) p, ctx));
    }

    @Override
    public Task cancelTask(CancelTaskParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_CANCEL_TASK, params, context,
                (p, ctx) -> delegate.cancelTask((CancelTaskParams) p, ctx));
    }

    @Override
    public ListTasksResult listTasks(ListTasksParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_LIST_TASKS, params, context,
                (p, ctx) -> delegate.listTasks((ListTasksParams) p, ctx));
    }

    @Override
    public TaskPushNotificationConfig createTaskPushNotificationConfiguration(
            TaskPushNotificationConfig params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_CREATE_PUSH, params, context,
                (p, ctx) -> delegate.createTaskPushNotificationConfiguration((TaskPushNotificationConfig) p, ctx));
    }

    @Override
    public TaskPushNotificationConfig getTaskPushNotificationConfiguration(
            GetTaskPushNotificationConfigParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_GET_PUSH, params, context,
                (p, ctx) -> delegate.getTaskPushNotificationConfiguration(
                        (GetTaskPushNotificationConfigParams) p, ctx));
    }

    @Override
    public ListTaskPushNotificationConfigsResult listTaskPushNotificationConfigurations(
            ListTaskPushNotificationConfigsParams params, @Nullable ClientCallContext context) throws A2AClientException {
        return runSimple(SPAN_LIST_PUSH, params, context,
                (p, ctx) -> delegate.listTaskPushNotificationConfigurations(
                        (ListTaskPushNotificationConfigsParams) p, ctx));
    }

    @Override
    public void deleteTaskPushNotificationConfigurations(
            DeleteTaskPushNotificationConfigParams params, @Nullable ClientCallContext context) throws A2AClientException {
        runSimple(SPAN_DELETE_PUSH, params, context, (p, ctx) -> {
            delegate.deleteTaskPushNotificationConfigurations((DeleteTaskPushNotificationConfigParams) p, ctx);
            return p;
        });
    }

    @Override
    public void subscribeToTask(TaskIdParams params, Consumer<StreamingEventKind> onEvent,
            Consumer<Throwable> onError, @Nullable ClientCallContext context) throws A2AClientException {
        runStreaming(SPAN_SUBSCRIBE, params, context, null, onEvent, onError,
                (outbound, observed, observedError) ->
                        delegate.subscribeToTask(params, observed, observedError, outbound));
    }

    @Override
    public AgentCard getExtendedAgentCard(GetExtendedAgentCardParams params, @Nullable ClientCallContext context)
            throws A2AClientException {
        return runSimple(SPAN_EXTENDED_CARD, params, context,
                (p, ctx) -> delegate.getExtendedAgentCard((GetExtendedAgentCardParams) p, ctx));
    }

    @Override
    public void close() {
        delegate.close();
    }

    private @Nullable Span startEntrySpan(String name, Object params, @Nullable ClientCallContext context) {
        boolean traceActive =
                ObservabilityRuntime.isTraceEnabled() && config.traceEnabled() && config.enabled();
        if (traceActive && config.spanFilter() != null && !config.invokeSpanFilter(name,
                A2AJavaAttributeExtractors.requestAttributes(name, params))) {
            LlmUsageStashHolder.clear();
            return null;
        }
        LlmUsageStashHolder.clear();
        if (!traceActive) {
            return null;
        }
        try {
            SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(name)
                    .setSpanKind(SpanKind.CLIENT);
            Context caller = TracePropagation.extract(safeHeaders(context));
            if (caller != null) {
                builder.setParent(caller);
            } else {
                builder.setParent(Context.root());
            }
            ClientCallFields fields = clientCallFields(name, params);
            CallCore.writeClientCallAttributes(builder, fields, null);
            if (params instanceof MessageSendParams p && p.message() != null) {
                applyTemplateAttributes(builder, p.message().metadata());
            }
            applyAttributeProvider(builder, name, fields);
            Span span = builder.startSpan();
            applyUsageAttributes(span);
            return span;
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to start client entry span {}", name, e);
            return null;
        }
    }

    private ClientCallFields clientCallFields(String name, Object params) {
        String taskId = null;
        String contextId = null;
        String messageId = null;
        String role = null;
        List<String> extensions = null;
        Long partsCount = null;
        Map<String, Object> metadata = null;
        if (params instanceof MessageSendParams p && p.message() != null) {
            Message message = p.message();
            taskId = message.taskId();
            contextId = message.contextId();
            messageId = message.messageId();
            role = message.role() != null ? message.role().name() : null;
            extensions = message.extensions();
            partsCount = message.parts() != null ? (long) message.parts().size() : null;
            metadata = message.metadata();
        } else if (params instanceof TaskQueryParams queryParams) {
            taskId = queryParams.id();
        } else if (params instanceof CancelTaskParams cancelParams) {
            taskId = cancelParams.id();
        } else if (params instanceof TaskIdParams taskIdParams) {
            taskId = taskIdParams.id();
        }
        return new ClientCallFields(name, taskId, contextId, messageId, role, extensions, partsCount,
                A2AJavaAttributeExtractors.transportOf(delegate), metadata, config);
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

    /**
     * Final request-attribute step (spec §12.6): {@code config.attributeProvider} receives the
     * client request-attribute snapshot and its returned entries are appended per key.
     */
    private void applyAttributeProvider(SpanBuilder builder, String spanName, ClientCallFields fields) {
        try {
            Map<String, Object> extra = config.invokeAttributeProvider(spanName,
                    CallCore.clientCallAttributeSnapshot(fields, null));
            if (extra != null) {
                extra.forEach((key, value) -> setSpanAttribute(builder, String.valueOf(key), value));
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply attribute provider for span {}", spanName, e);
        }
    }

    private <T> T runSimple(String spanName, Object params, @Nullable ClientCallContext context, SpanFunction<T> call)
            throws A2AClientException {
        Span entry = startEntrySpan(spanName, params, context);
        long started = System.nanoTime();
        try {
            captureRequestPayload(entry, params);
            T result = call.apply(params, injectTraceparent(context,
                    entry == null ? SpanContext.getInvalid() : entry.getSpanContext()));
            captureResponse(entry, result, spanName);
            captureResponsePayload(entry, result);
            if (entry != null) {
                CallCore.setCallStatus(entry, null);
            }
            recordMetrics(spanName, started);
            return result;
        } catch (RuntimeException e) {
            if (entry != null) {
                CallCore.setCallStatus(entry, e);
            }
            recordMetrics(spanName, started);
            throw e;
        } finally {
            if (entry != null) {
                entry.end();
            }
        }
    }

    private void runStreaming(String spanName, Object params, @Nullable ClientCallContext context,
            @Nullable String conversationId, Consumer<StreamingEventKind> onEvent, Consumer<Throwable> onError,
            StreamingCall call) throws A2AClientException {
        Span entry = startEntrySpan(spanName, params, context);
        SpanContext entryContext = entry == null ? SpanContext.getInvalid() : entry.getSpanContext();
        if (entry != null) {
            CallCore.setCallStatus(entry, null);
            entry.end();
        }
        AtomicReference<StreamingEventKind> currentEvent = new AtomicReference<>();
        A2ATStreamObserver observer = new A2ATStreamObserver(ObservabilityRuntime.tracer(),
                spanName, SpanKind.CLIENT, entryContext, eventEnricher(conversationId, currentEvent));
        long started = System.nanoTime();
        try {
            ClientCallContext outbound = injectTraceparent(context, entryContext);
            Consumer<StreamingEventKind> observed = event -> {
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
                    onEvent.accept(event);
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
                if (A2AJavaAttributeExtractors.classifyEvent(event).terminal()) {
                    logTaskResponse(event);
                    observer.endStream(null);
                }
                if (event instanceof Message message && A2AJavaAttributeExtractors.isNegotiationMessage(message)) {
                    startNegotiationSpan(spanName, message, entryContext);
                }
            };
            Consumer<Throwable> observedError = error -> {
                observer.endStream(error instanceof CancellationException ? new CancellationException() : error);
                onError.accept(error);
            };
            call.apply(outbound, observed, observedError);
        } catch (RuntimeException e) {
            observer.endStream(e instanceof CancellationException ? new CancellationException() : e);
            recordMetrics(spanName, started);
            throw e;
        }
        recordMetrics(spanName, started);
    }

    private @Nullable ClientCallContext injectTraceparent(@Nullable ClientCallContext context,
            SpanContext entryContext) {
        try {
            Map<String, String> headers = new HashMap<>();
            if (context != null && context.getHeaders() != null) {
                headers.putAll(context.getHeaders());
            }
            TracePropagation.inject(headers, Context.root().with(Span.wrap(entryContext)));
            Map<String, Object> state = context != null ? context.getState() : Map.of();
            return new ClientCallContext(state, headers);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to inject traceparent into outbound context", e);
            return context;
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
                SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(spanName).setSpanKind(SpanKind.CLIENT);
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

    private void applyUsageAttributes(Span span) {
        try {
            LlmUsageStash usage = LlmUsageStashHolder.getAndClear();
            if (usage == null) {
                return;
            }
            if (usage.inputTokens() != null) {
                span.setAttribute(A2ATAttributes.ATTR_GEN_AI_USAGE_INPUT_TOKENS, usage.inputTokens());
            }
            if (usage.outputTokens() != null) {
                span.setAttribute(A2ATAttributes.ATTR_GEN_AI_USAGE_OUTPUT_TOKENS, usage.outputTokens());
            }
            if (usage.requestModel() != null && !usage.requestModel().isEmpty()) {
                span.setAttribute(A2ATAttributes.ATTR_GEN_AI_REQUEST_MODEL, usage.requestModel());
            }
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to apply llm usage attributes", e);
        }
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

    private void logTaskResponse(StreamingEventKind event) {
        try {
            if (!config.payloadLogEnabled()) {
                return;
            }
            EventInfo info = A2AJavaAttributeExtractors.classifyEvent(event);
            Map<String, Object> fields = new LinkedHashMap<>();
            if (info.taskId() != null) {
                fields.put("task.id", info.taskId());
            }
            if (info.taskStatus() != null) {
                fields.put("task.status", info.taskStatus());
            }
            String json = PayloadExtractor.toJson(event);
            ObservabilityLogs.logEvent(LOG_TASK_RESPONSE, Level.INFO, fields, json, config);
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to log task response", e);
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

    private void recordMetrics(String operationName, long startedNanos) {
        CallCore.recordClientCallMetrics(operationName, startedNanos, config);
    }

    private static Map<String, String> safeHeaders(@Nullable ClientCallContext context) {
        if (context == null || context.getHeaders() == null) {
            return Map.of();
        }
        return context.getHeaders();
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

    private static void setSpanAttribute(Span span, String key, @Nullable Object value) {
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

    @FunctionalInterface
    private interface SpanFunction<T> {
        T apply(Object params, @Nullable ClientCallContext context) throws A2AClientException;
    }

    @FunctionalInterface
    private interface StreamingCall {
        void apply(@Nullable ClientCallContext outbound, Consumer<StreamingEventKind> onEvent,
                Consumer<Throwable> onError) throws A2AClientException;
    }
}

