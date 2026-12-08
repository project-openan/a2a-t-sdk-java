/*
 * Copyright (c) 2026 Huawei Technologies Co., Ltd.
 * All Rights Reserved.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License"); you may
 *    not use this file except in compliance with the License. You may obtain
 *    a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *    License for the specific language governing permissions and limitations
 *    under the License.
 */

package net.openan.a2at.sdk.observability;

import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Observability configuration: explicit builder > .env map > system env > spec defaults. */
public record A2ATObservabilityConfig(
        boolean enabled,
        boolean traceEnabled,
        boolean metricEnabled,
        boolean logEnabled,
        @Nullable String endpoint,
        String protocol,
        @Nullable String serviceName,
        @Nullable String agentRole,
        @Nullable String taskTypeRegex,
        @Nullable String notificationTopicRegex,
        @Nullable String authorizationPolicyOperationTypeRegex,
        boolean payloadLogEnabled,
        int payloadLogMaxLength,
        @Nullable UnaryOperator<String> payloadRedactor,
        @Nullable Function<Object, Object> parentContextProvider,
        @Nullable Map<String, String> otlpHeaders,
        boolean eventSpanEnabled,
        @Nullable BiPredicate<String, Map<String, Object>> spanFilter,
        @Nullable List<String> scopeAllowlist,
        @Nullable Sampler sampler,
        @Nullable BiFunction<String, Map<String, Object>, Map<String, Object>> attributeProvider) {

    private static final Logger LOG = LoggerFactory.getLogger(A2ATObservabilityConfig.class);

    public static final String ENV_ENABLED = "A2AT_OBSERVABILITY_ENABLED";
    public static final String ENV_TRACE = "A2AT_TRACE_ENABLED";
    public static final String ENV_METRIC = "A2AT_METRIC_ENABLED";
    public static final String ENV_LOG = "A2AT_LOG_ENABLED";
    public static final String ENV_ENDPOINT = "OTEL_EXPORTER_OTLP_ENDPOINT";
    public static final String ENV_PROTOCOL = "A2AT_EXPORTER_PROTOCOL";
    public static final String ENV_OTEL_PROTOCOL = "OTEL_EXPORTER_OTLP_PROTOCOL";
    public static final String ENV_OTLP_HEADERS = "OTEL_EXPORTER_OTLP_HEADERS";
    public static final String ENV_SERVICE_NAME = "A2AT_SERVICE_NAME";
    public static final String ENV_OTEL_SERVICE_NAME = "OTEL_SERVICE_NAME";
    public static final String ENV_AGENT_ROLE = "A2AT_AGENT_ROLE";
    public static final String ENV_PAYLOAD_LOG_ENABLED = "A2AT_LOGS_PAYLOAD_ENABLED";
    public static final String ENV_PAYLOAD_LOG_MAX_LENGTH = "A2AT_LOGS_PAYLOAD_MAX_LENGTH";
    public static final String ENV_CONSOLE_EXPORTER = "A2AT_CONSOLE_EXPORTER";
    public static final String ENV_EVENT_SPAN_ENABLED = "A2AT_EVENT_SPAN_ENABLED";

    public static final String DEFAULT_PROTOCOL = "grpc";
    public static final int DEFAULT_PAYLOAD_LOG_MAX_LENGTH = 4096;
    public static final String DEFAULT_SERVICE_NAME = "a2a-t-agent";

    public static A2ATObservabilityConfig fromEnv() {
        return fromMap(Map.of());
    }

    /** @param values .env file values (take precedence over system env); missing keys fall back to env then defaults */
    public static A2ATObservabilityConfig fromMap(Map<String, String> values) {
        Builder b = new Builder();
        b.enabled = bool(values, ENV_ENABLED, true);
        b.traceEnabled = bool(values, ENV_TRACE, true);
        b.metricEnabled = bool(values, ENV_METRIC, true);
        b.logEnabled = bool(values, ENV_LOG, true);
        b.endpoint = str(values, ENV_ENDPOINT);
        b.protocol = resolveProtocol(null, str(values, ENV_PROTOCOL), str(values, ENV_OTEL_PROTOCOL));
        String fromSdkKey = str(values, ENV_SERVICE_NAME);
        b.serviceName = fromSdkKey != null ? fromSdkKey : str(values, ENV_OTEL_SERVICE_NAME);
        b.payloadLogEnabled = bool(values, ENV_PAYLOAD_LOG_ENABLED, false);
        b.payloadLogMaxLength = intOr(values, ENV_PAYLOAD_LOG_MAX_LENGTH, DEFAULT_PAYLOAD_LOG_MAX_LENGTH);
        b.eventSpanEnabled = bool(values, ENV_EVENT_SPAN_ENABLED, true);
        return b.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.enabled = enabled;
        b.traceEnabled = traceEnabled;
        b.metricEnabled = metricEnabled;
        b.logEnabled = logEnabled;
        b.endpoint = endpoint;
        b.protocol = protocol;
        b.serviceName = serviceName;
        b.agentRole = resolveAgentRole();
        b.taskTypeRegex = taskTypeRegex;
        b.notificationTopicRegex = notificationTopicRegex;
        b.authorizationPolicyOperationTypeRegex = authorizationPolicyOperationTypeRegex;
        b.payloadLogEnabled = payloadLogEnabled;
        b.payloadLogMaxLength = payloadLogMaxLength;
        b.payloadRedactor = payloadRedactor;
        b.parentContextProvider = parentContextProvider;
        b.otlpHeaders = otlpHeaders;
        b.eventSpanEnabled = eventSpanEnabled;
        b.spanFilter = spanFilter;
        b.scopeAllowlist = scopeAllowlist;
        b.sampler = sampler;
        b.attributeProvider = attributeProvider;
        return b;
    }

    /**
     * Creation-time span filter gate (spec §12.5): {@code false} drops the span before it is
     * started (no span, no client header injection; business flow continues). The filter receives
     * the span name and a defensive snapshot of the span attributes; a {@code null} filter always
     * creates, and a throwing filter WARNs and defaults to creating (bad filters never lose
     * telemetry).
     */
    public boolean invokeSpanFilter(String spanName, @Nullable Map<String, Object> attributes) {
        BiPredicate<String, Map<String, Object>> filter = spanFilter;
        if (filter == null) {
            return true;
        }
        try {
            Map<String, Object> snapshot =
                    attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
            return filter.test(spanName, snapshot);
        } catch (RuntimeException e) {
            LOG.warn("a2at: spanFilter failed for span {}; defaulting to create", spanName, e);
            return true;
        }
    }

    /**
     * Custom attribute extension point (spec §12.6): receives the span name plus a defensive
     * snapshot of the request attributes; the returned map's entries are appended to the span.
     * No raw span exposure — the provider only ever sees plain maps. A {@code null} provider is a
     * no-op ({@code null} result); a throwing provider or a non-Map return WARNs and yields
     * {@code null} (bad providers never lose telemetry).
     */
    public @Nullable Map<String, Object> invokeAttributeProvider(String spanName,
            @Nullable Map<String, Object> attributes) {
        BiFunction<String, Map<String, Object>, Map<String, Object>> provider = attributeProvider;
        if (provider == null) {
            return null;
        }
        try {
            Map<String, Object> snapshot =
                    attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
            Object result = provider.apply(spanName, snapshot);
            if (!(result instanceof Map)) {
                LOG.warn("a2at: attributeProvider for span {} returned a non-Map; ignoring", spanName);
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> extra = (Map<String, Object>) result;
            return extra;
        } catch (RuntimeException e) {
            LOG.warn("a2at: attributeProvider failed for span {}; ignoring extra attributes", spanName, e);
            return null;
        }
    }

    /** Agent role: env-only opt-in (no builder default). */
    public @Nullable String resolveAgentRole() {
        String role = System.getProperty(ENV_AGENT_ROLE, System.getenv(ENV_AGENT_ROLE));
        return role == null || role.isBlank() ? null : role.trim();
    }

    static String normalizeProtocol(@Nullable String raw) {
        String value = (raw == null ? DEFAULT_PROTOCOL : raw).trim().toLowerCase(Locale.ROOT);
        if (value.equals("grpc")) {
            return "grpc";
        }
        if (value.equals("http") || value.equals("http/protobuf")) {
            return "http/protobuf";
        }
        LOG.warn("a2at: invalid exporter protocol {}; falling back to grpc", raw);
        return DEFAULT_PROTOCOL;
    }

    /**
     * Protocol resolution chain (spec §12.4 E2): explicit parameter &gt; A2AT_EXPORTER_PROTOCOL &gt;
     * OTEL_EXPORTER_OTLP_PROTOCOL &gt; grpc. Blank/unset candidates are skipped; invalid values
     * normalize back to grpc.
     */
    static String resolveProtocol(
            @Nullable String explicit, @Nullable String a2atRaw, @Nullable String otelRaw) {
        if (explicit != null && !explicit.isBlank()) {
            return normalizeProtocol(explicit);
        }
        if (a2atRaw != null && !a2atRaw.isBlank()) {
            return normalizeProtocol(a2atRaw);
        }
        if (otelRaw != null && !otelRaw.isBlank()) {
            return normalizeProtocol(otelRaw);
        }
        return DEFAULT_PROTOCOL;
    }

    private static @Nullable String str(Map<String, String> values, String key) {
        String v = values.get(key);
        if (v != null && !v.isBlank()) {
            return v.trim();
        }
        String env = System.getenv(key);
        return env == null || env.isBlank() ? null : env.trim();
    }

    private static boolean bool(Map<String, String> values, String key, boolean def) {
        String v = str(values, key);
        if (v == null) {
            return def;
        }
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "1", "true", "yes", "on" -> true;
            default -> false;
        };
    }

    private static int intOr(Map<String, String> values, String key, int def) {
        String v = str(values, key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static final class Builder {
        private boolean enabled = true;
        private boolean traceEnabled = true;
        private boolean metricEnabled = true;
        private boolean logEnabled = true;
        private @Nullable String endpoint;
        private String protocol = DEFAULT_PROTOCOL;
        private @Nullable String serviceName;
        private @Nullable String agentRole;
        private @Nullable String taskTypeRegex;
        private @Nullable String notificationTopicRegex;
        private @Nullable String authorizationPolicyOperationTypeRegex;
        private boolean payloadLogEnabled;
        private int payloadLogMaxLength = DEFAULT_PAYLOAD_LOG_MAX_LENGTH;
        private @Nullable UnaryOperator<String> payloadRedactor;
        private @Nullable Function<Object, Object> parentContextProvider;
        private @Nullable Map<String, String> otlpHeaders;
        private boolean eventSpanEnabled = true;
        private @Nullable BiPredicate<String, Map<String, Object>> spanFilter;
        private @Nullable List<String> scopeAllowlist;
        private @Nullable Sampler sampler;
        private @Nullable BiFunction<String, Map<String, Object>, Map<String, Object>> attributeProvider;

        public Builder enabled(boolean v) {
            this.enabled = v;
            return this;
        }

        public Builder traceEnabled(boolean v) {
            this.traceEnabled = v;
            return this;
        }

        public Builder metricEnabled(boolean v) {
            this.metricEnabled = v;
            return this;
        }

        public Builder logEnabled(boolean v) {
            this.logEnabled = v;
            return this;
        }

        public Builder endpoint(@Nullable String v) {
            this.endpoint = v;
            return this;
        }

        public Builder protocol(String v) {
            this.protocol = normalizeProtocol(v);
            return this;
        }

        public Builder serviceName(@Nullable String v) {
            this.serviceName = v;
            return this;
        }

        public Builder agentRole(@Nullable String v) {
            this.agentRole = v;
            return this;
        }

        public Builder taskTypeRegex(@Nullable String v) {
            this.taskTypeRegex = v;
            return this;
        }

        public Builder notificationTopicRegex(@Nullable String v) {
            this.notificationTopicRegex = v;
            return this;
        }

        public Builder authorizationPolicyOperationTypeRegex(@Nullable String v) {
            this.authorizationPolicyOperationTypeRegex = v;
            return this;
        }

        public Builder payloadLogEnabled(boolean v) {
            this.payloadLogEnabled = v;
            return this;
        }

        public Builder payloadLogMaxLength(int v) {
            this.payloadLogMaxLength = v;
            return this;
        }

        public Builder payloadRedactor(@Nullable UnaryOperator<String> v) {
            this.payloadRedactor = v;
            return this;
        }

        /** Server parent provider: input = the ServerCallContext object, output = Context|SpanContext|traceparent String|null. */
        public Builder parentContextProvider(@Nullable Function<Object, Object> v) {
            this.parentContextProvider = v;
            return this;
        }

        /**
         * OTLP exporter headers (spec §12.4 E1): applied to all three OTLP exporters at setup time.
         * Never read from env here — the {@code OTEL_EXPORTER_OTLP_HEADERS} env fallback is resolved
         * in {@code ObservabilitySetup}.
         */
        public Builder otlpHeaders(@Nullable Map<String, String> v) {
            if (v == null) {
                this.otlpHeaders = null;
                return this;
            }
            this.otlpHeaders = Collections.unmodifiableMap(new LinkedHashMap<>(v));
            return this;
        }

        /**
         * Gates only the {@code -event} observation spans (spec §12.5); entry/negotiation/push
         * spans and event logs are unaffected. Env {@code A2AT_EVENT_SPAN_ENABLED}, default true.
         */
        public Builder eventSpanEnabled(boolean v) {
            this.eventSpanEnabled = v;
            return this;
        }

        /**
         * Creation-time span filter (spec §12.5): receives the span name plus a defensive
         * attribute snapshot; returning {@code false} drops the span before start. Applied to
         * client/server entry, negotiation, push and {@code -event} spans.
         */
        public Builder spanFilter(@Nullable BiPredicate<String, Map<String, Object>> v) {
            this.spanFilter = v;
            return this;
        }

        /**
         * Instrumentation-scope allowlist (spec §12.5): when non-empty, setup wraps the effective
         * sampler so spans from scopes outside the list are dropped. Builder-only opt-in.
         */
        public Builder scopeAllowlist(@Nullable List<String> v) {
            this.scopeAllowlist = v == null ? null : List.copyOf(v);
            return this;
        }

        /**
         * Custom {@link Sampler} handed to the SDK-installed tracer provider (spec §12.5);
         * {@code null} keeps the SDK default (always-on). Composes with {@link #scopeAllowlist}.
         */
        public Builder sampler(@Nullable Sampler v) {
            this.sampler = v;
            return this;
        }

        /**
         * Custom attribute provider (spec §12.6): receives the span name plus a defensive
         * request-attribute snapshot; the returned entries are appended to the span per key.
         * Builder-only opt-in, {@code null} default (no-op).
         */
        public Builder attributeProvider(@Nullable BiFunction<String, Map<String, Object>, Map<String, Object>> v) {
            this.attributeProvider = v;
            return this;
        }

        public A2ATObservabilityConfig build() {
            if (payloadLogMaxLength <= 0) {
                throw new IllegalArgumentException("payloadLogMaxLength must be positive");
            }
            String name = serviceName != null ? serviceName : System.getenv(ENV_SERVICE_NAME);
            if (name == null || name.isBlank()) {
                name = System.getenv(ENV_OTEL_SERVICE_NAME);
            }
            return new A2ATObservabilityConfig(
                    enabled,
                    traceEnabled,
                    metricEnabled,
                    logEnabled,
                    endpoint,
                    protocol,
                    name == null || name.isBlank() ? DEFAULT_SERVICE_NAME : name.trim(),
                    agentRole,
                    taskTypeRegex,
                    notificationTopicRegex,
                    authorizationPolicyOperationTypeRegex,
                    payloadLogEnabled,
                    payloadLogMaxLength,
                    payloadRedactor,
                    parentContextProvider,
                    otlpHeaders,
                    eventSpanEnabled,
                    spanFilter,
                    scopeAllowlist,
                    sampler,
                    attributeProvider);
        }
    }
}
