package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.ObservabilitySetup;
import net.openan.a2at.sdk.observability.TracePropagation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manual transport-agnostic client-call API (spec §12.1): wraps ONE client protocol call with the
 * same span / attribute / parent-chain / metric standard as the transport decorator, both sharing
 * {@link CallCore}. Intended for custom {@code ClientTransport} implementations that bypass the
 * decorator.
 *
 * <p>Builder-terminated-by-{@code start()} shape is chosen over an options record / multi-arg
 * factory: eleven mostly-optional parameters stay readable and the builder remains extensible
 * (the Task 8 attribute provider links in without signature churn). {@code config(null)} resolves
 * to {@link A2ATObservabilityConfig#fromEnv()}.
 *
 * <p>Semantics (aligned with the Python a2at_client_call): {@code ensureConfigured} runs first so
 * the metrics-only path is ready; master switch off / {@code config.enabled=false} → pure no-op
 * (headers passed through unchanged, no span, no metrics); trace enabled → span creation with
 * parent chain {@code headers["traceparent"]} &gt; ambient current context &gt; new root (invalid
 * traceparent falls through), full attribute parity, traceparent injection into the headers and
 * the span made current for the call body; span creation failure → WARN + {@code null} span, the
 * body still executes. Documented convention: reusing the same headers map for a subsequent call
 * chains the next span under the previous one, because the previous call injected its own
 * traceparent and injection never overwrites an existing entry.
 */
public final class A2ATClientCalls {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");

    private A2ATClientCalls() {}

    /**
     * Starts a client protocol call: {@code A2ATClientCalls.a2atClientCall("SendMessage")
     * .taskId(...)...start()} → {@link A2ATClientCall} (try-with-resources or manual close).
     */
    public static A2ATClientCallBuilder a2atClientCall(String operation) {
        return new A2ATClientCallBuilder(operation);
    }

    /** Options builder terminated by {@link #start()}; unset options stay {@code null} and are omitted. */
    public static final class A2ATClientCallBuilder {

        private final String operation;
        private @Nullable Map<String, String> headers;
        private @Nullable String taskId;
        private @Nullable String contextId;
        private @Nullable String messageId;
        private @Nullable String role;
        private @Nullable List<String> extensions;
        private @Nullable Long partsCount;
        private @Nullable String transport;
        private @Nullable Map<String, Object> messageMetadata;
        private @Nullable Map<String, Object> attributes;
        private @Nullable A2ATObservabilityConfig config;

        private A2ATClientCallBuilder(String operation) {
            this.operation = operation;
        }

        /**
         * Outbound header carrier used as-is (traceparent injected in place); {@code null} (the
         * default) creates a self-managed LinkedHashMap retrievable via
         * {@link A2ATClientCall#getHeaders()}.
         */
        public A2ATClientCallBuilder headers(@Nullable Map<String, String> headers) {
            this.headers = headers;
            return this;
        }

        public A2ATClientCallBuilder taskId(@Nullable String taskId) {
            this.taskId = taskId;
            return this;
        }

        public A2ATClientCallBuilder contextId(@Nullable String contextId) {
            this.contextId = contextId;
            return this;
        }

        public A2ATClientCallBuilder messageId(@Nullable String messageId) {
            this.messageId = messageId;
            return this;
        }

        public A2ATClientCallBuilder role(@Nullable String role) {
            this.role = role;
            return this;
        }

        public A2ATClientCallBuilder extensions(@Nullable List<String> extensions) {
            this.extensions = extensions;
            return this;
        }

        public A2ATClientCallBuilder partsCount(@Nullable Long partsCount) {
            this.partsCount = partsCount;
            return this;
        }

        public A2ATClientCallBuilder transport(@Nullable String transport) {
            this.transport = transport;
            return this;
        }

        /** Message metadata feeding extension.name / negotiation / regex business attributes. */
        public A2ATClientCallBuilder messageMetadata(@Nullable Map<String, Object> messageMetadata) {
            this.messageMetadata = messageMetadata;
            return this;
        }

        /** Extra span attributes written per key after the standard parity set. */
        public A2ATClientCallBuilder attributes(@Nullable Map<String, Object> attributes) {
            this.attributes = attributes;
            return this;
        }

        /** Explicit config; {@code null} (the default) resolves to {@code fromEnv()}. */
        public A2ATClientCallBuilder config(@Nullable A2ATObservabilityConfig config) {
            this.config = config;
            return this;
        }

        /**
         * Creates the call: resolves config, runs {@code ensureConfigured} first (metrics-only
         * path), then applies the no-op / trace gates described in the class javadoc. Never
         * throws for observability reasons — setup failures degrade to a {@code null} span.
         */
        public A2ATClientCall start() {
            A2ATObservabilityConfig resolved = config != null ? config : A2ATObservabilityConfig.fromEnv();
            ObservabilitySetup.ensureConfigured(resolved);
            Map<String, String> carrier = headers != null ? headers : new LinkedHashMap<>();
            long startedNanos = System.nanoTime();
            boolean signalEnabled = ObservabilityRuntime.isEnabled() && resolved.enabled();
            if (!signalEnabled) {
                return new A2ATClientCall(operation, startedNanos, resolved, false, carrier, null, null);
            }
            Span span = null;
            Scope scope = null;
            if (ObservabilityRuntime.isTraceEnabled() && resolved.traceEnabled()) {
                try {
                    CallCore.ClientCallFields fields = new CallCore.ClientCallFields(operation, taskId, contextId,
                            messageId, role, extensions, partsCount, transport, messageMetadata, resolved);
                    // span_filter snapshot gate (spec §12.5): a dropped call span skips span
                    // creation and header injection; the body and close() keep working and
                    // metrics still record.
                    if (resolved.invokeSpanFilter(operation,
                            CallCore.clientCallAttributeSnapshot(fields, attributes))) {
                        SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(operation)
                                .setSpanKind(SpanKind.CLIENT);
                        Context parent = TracePropagation.contextFromTraceparent(
                                carrier.get(TracePropagation.TRACEPARENT_HEADER));
                        if (parent != null) {
                            builder.setParent(parent);
                        } // else: ambient current context; an empty ambient resolves to a new root
                        CallCore.writeClientCallAttributes(builder, fields, attributes);
                        span = builder.startSpan();
                        CallCore.injectTraceparentFromSpan(carrier, span);
                        scope = span.makeCurrent();
                    }
                } catch (RuntimeException e) {
                    LOG.warn("a2at: failed to start client call span {}", operation, e);
                    if (scope != null) {
                        scope.close();
                    }
                    if (span != null) {
                        span.end();
                    }
                    span = null;
                    scope = null;
                }
            }
            return new A2ATClientCall(operation, startedNanos, resolved, true, carrier, span, scope);
        }
    }
}
