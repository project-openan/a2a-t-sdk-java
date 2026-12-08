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

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporterBuilder;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporterBuilder;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporterBuilder;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporter;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporterBuilder;
import io.opentelemetry.exporter.otlp.metrics.OtlpGrpcMetricExporter;
import io.opentelemetry.exporter.otlp.metrics.OtlpGrpcMetricExporterBuilder;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporterBuilder;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.OpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lazy auto-config of all three signals; user-registered providers are never overridden.
 *
 * <p>Lifecycle (spec §12.4 E3): created providers are registered in {@link #INSTALLED_PROVIDERS}
 * for {@link #flush(int)} / {@link #shutdown()}; diagnostics via {@link #otelStatus()}.
 */
public final class ObservabilitySetup {

    private static final Logger LOG = LoggerFactory.getLogger(ObservabilitySetup.class);
    private static final AtomicBoolean CONFIGURED = new AtomicBoolean(false);
    private static final int DEFAULT_FLUSH_TIMEOUT_SECONDS = 5;
    private static final int SHUTDOWN_TIMEOUT_SECONDS = 5;
    private static final String OTLP_GRPC_TRACE_CLASS =
            "io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter";
    private static final String OTLP_HTTP_TRACE_CLASS =
            "io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter";

    /** Providers installed by this module's auto-config (spec §12.4 E3); tests may inspect. */
    static final List<Object> INSTALLED_PROVIDERS = new CopyOnWriteArrayList<>();

    /** Test-only seam simulating OTLP exporter package absence. */
    static @Nullable Boolean otlpPresentOverride;

    private ObservabilitySetup() {}

    public static boolean isConfigured() {
        return CONFIGURED.get();
    }

    /** Test-only: clears the configured flag (mirrors GlobalOpenTelemetry.resetForTest). */
    static void resetForTest() {
        CONFIGURED.set(false);
        INSTALLED_PROVIDERS.clear();
        otlpPresentOverride = null;
    }

    public static void ensureConfigured() {
        ensureConfigured(A2ATObservabilityConfig.fromEnv());
    }

    public static void ensureConfigured(A2ATObservabilityConfig config) {
        if (!ObservabilityRuntime.isEnabled() || !config.enabled()) {
            return;
        }
        if (!sdkAvailable()) {
            return;
        }
        if (GlobalOpenTelemetry.isSet()) {
            LOG.debug("a2at: global OTel already registered; skipping auto-config");
            return;
        }
        if (!CONFIGURED.compareAndSet(false, true)) {
            return;
        }
        try {
            configure(config);
        } catch (IllegalStateException alreadySet) {
            CONFIGURED.set(false);
            LOG.debug("a2at: global OTel already registered; skipping auto-config");
        } catch (RuntimeException e) {
            CONFIGURED.set(false);
            LOG.warn("a2at: otel auto-config failed", e);
        }
    }

    /** setup with protocol resolved via the config chain (A2AT_EXPORTER_PROTOCOL &gt; OTEL var &gt; grpc). */
    public static void setup(@Nullable String endpoint, @Nullable String serviceName) {
        setup(endpoint, serviceName, null);
    }

    /** setup with an explicit protocol overriding the env chain; null/blank falls back to the chain. */
    public static void setup(@Nullable String endpoint, @Nullable String serviceName, @Nullable String protocol) {
        ensureConfigured(setupConfig(endpoint, serviceName, protocol));
    }

    static A2ATObservabilityConfig setupConfig(
            @Nullable String endpoint, @Nullable String serviceName, @Nullable String protocol) {
        return A2ATObservabilityConfig.builder()
                .endpoint(endpoint)
                .serviceName(serviceName)
                .protocol(A2ATObservabilityConfig.resolveProtocol(
                        protocol,
                        System.getenv(A2ATObservabilityConfig.ENV_PROTOCOL),
                        System.getenv(A2ATObservabilityConfig.ENV_OTEL_PROTOCOL)))
                .build();
    }

    public static boolean flush() {
        return flush(DEFAULT_FLUSH_TIMEOUT_SECONDS);
    }

    /** forceFlush on every installed provider; a single failure WARNs and does not block the rest. */
    public static boolean flush(int timeoutSeconds) {
        boolean allFlushed = true;
        for (Object provider : List.copyOf(INSTALLED_PROVIDERS)) {
            allFlushed &= flushProvider(provider, timeoutSeconds);
        }
        return allFlushed;
    }

    private static boolean flushProvider(Object provider, int timeoutSeconds) {
        try {
            if (provider instanceof SdkTracerProvider sdk) {
                return sdk.forceFlush().join(timeoutSeconds, TimeUnit.SECONDS).isSuccess();
            }
            if (provider instanceof SdkMeterProvider sdk) {
                return sdk.forceFlush().join(timeoutSeconds, TimeUnit.SECONDS).isSuccess();
            }
            if (provider instanceof SdkLoggerProvider sdk) {
                return sdk.forceFlush().join(timeoutSeconds, TimeUnit.SECONDS).isSuccess();
            }
        } catch (RuntimeException | Error e) {
            LOG.warn("a2at: otel provider flush failed", e);
            return false;
        }
        return true;
    }

    /** Shuts down every installed provider and clears the registry; idempotent, never throws. */
    public static void shutdown() {
        List<Object> providers = List.copyOf(INSTALLED_PROVIDERS);
        INSTALLED_PROVIDERS.clear();
        for (Object provider : providers) {
            try {
                if (provider instanceof SdkTracerProvider sdk) {
                    sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } else if (provider instanceof SdkMeterProvider sdk) {
                    sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } else if (provider instanceof SdkLoggerProvider sdk) {
                    sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                }
            } catch (RuntimeException | Error e) {
                LOG.warn("a2at: otel provider shutdown failed", e);
            }
        }
    }

    private static void register(@Nullable Object provider) {
        if (provider != null) {
            INSTALLED_PROVIDERS.add(provider);
        }
    }

    public static OtelStatus otelStatus() {
        try {
            return statusFor(sdkPresent(), CONFIGURED.get(), GlobalOpenTelemetry.isSet());
        } catch (NoClassDefFoundError e) {
            return new OtelStatus(false, "opentelemetry not installed", "none");
        }
    }

    static OtelStatus statusFor(boolean otelInstalled, boolean configured, boolean globalSet) {
        if (!otelInstalled) {
            return new OtelStatus(false, "opentelemetry not installed", "none");
        }
        if (configured) {
            return new OtelStatus(true, "sdk auto-configured", "sdk");
        }
        if (globalSet) {
            return new OtelStatus(false, "user-installed provider detected; auto-config skipped", "user");
        }
        return new OtelStatus(false, "not yet configured", "none");
    }

    static Map<String, String> resolveOtlpHeaders(
            @Nullable A2ATObservabilityConfig config, @Nullable String envRaw) {
        if (config != null && config.otlpHeaders() != null && !config.otlpHeaders().isEmpty()) {
            return config.otlpHeaders();
        }
        return parseOtlpHeaders(envRaw);
    }

    /** Parses {@code k1=v1,k2=v2}; segments without '=' (or with empty key) are skipped. */
    static Map<String, String> parseOtlpHeaders(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String segment : raw.split(",")) {
            int splitAt = segment.indexOf('=');
            if (splitAt <= 0) {
                continue;
            }
            String key = segment.substring(0, splitAt).trim();
            if (key.isEmpty()) {
                continue;
            }
            parsed.put(key, segment.substring(splitAt + 1).trim());
        }
        return Collections.unmodifiableMap(parsed);
    }

    static boolean otlpExportersPresent(String protocol) {
        if (otlpPresentOverride != null) {
            return otlpPresentOverride;
        }
        String probe = "http/protobuf".equals(protocol) ? OTLP_HTTP_TRACE_CLASS : OTLP_GRPC_TRACE_CLASS;
        try {
            Class.forName(probe);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Console fallback is only honored when A2AT_CONSOLE_EXPORTER is explicitly set AND truthy. */
    static boolean explicitConsoleRequested() {
        String raw = System.getProperty(
                A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER,
                System.getenv(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER));
        return raw != null && truthy(raw);
    }

    private static boolean sdkAvailable() {
        try {
            Class.forName("io.opentelemetry.sdk.OpenTelemetrySdk");
            return true;
        } catch (ClassNotFoundException e) {
            LOG.warn("a2at: opentelemetry-sdk not on classpath; auto-config skipped");
            return false;
        }
    }

    private static boolean sdkPresent() {
        try {
            Class.forName("io.opentelemetry.sdk.OpenTelemetrySdk");
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static void configure(A2ATObservabilityConfig config) {
        Resource resource = buildResource(config);
        Exporters exporters = buildExporters(config);
        SdkTracerProvider tracerProvider = null;
        SdkTracerProvider registeredTracerProvider = null;
        SdkMeterProvider meterProvider = null;
        SdkLoggerProvider loggerProvider = null;
        if (exporters.span != null && config.traceEnabled() && ObservabilityRuntime.isTraceEnabled()) {
            if (!scopeAllowlistPermits(config)) {
                // OTel Java never passes the instrumentation scope to Sampler.shouldSample, so the
                // exclusion is enforced at provider level: an always-off provider with no span
                // processor keeps trace deterministically off (no recording, no export). It is
                // deliberately NOT registered in INSTALLED_PROVIDERS (no active signal to flush).
                // Skipping the provider entirely is not an option: the SDK builder would silently
                // auto-create a default always-on provider. Meter/logger providers are unaffected.
                tracerProvider = SdkTracerProvider.builder()
                        .setResource(resource)
                        .setSampler(Sampler.alwaysOff())
                        .build();
            } else {
                SdkTracerProviderBuilder tracerBuilder = SdkTracerProvider.builder().setResource(resource);
                Sampler sampler = resolveSampler(config);
                if (sampler != null) {
                    tracerBuilder.setSampler(sampler);
                }
                tracerProvider = tracerBuilder
                        .addSpanProcessor(BatchSpanProcessor.builder(exporters.span)
                                .setExporterTimeout(2, TimeUnit.SECONDS)
                                .build())
                        .build();
                registeredTracerProvider = tracerProvider;
            }
        }
        if (exporters.metric != null && config.metricEnabled() && ObservabilityRuntime.isMetricEnabled()) {
            meterProvider = SdkMeterProvider.builder()
                    .setResource(resource)
                    .registerMetricReader(PeriodicMetricReader.builder(exporters.metric)
                            .setInterval(30, TimeUnit.SECONDS)
                            .build())
                    .build();
        }
        if (exporters.log != null && config.logEnabled() && ObservabilityRuntime.isLogEnabled()) {
            loggerProvider = SdkLoggerProvider.builder()
                    .setResource(resource)
                    .addLogRecordProcessor(
                            BatchLogRecordProcessor.builder(exporters.log).build())
                    .build();
        }
        OpenTelemetrySdkBuilder builder = OpenTelemetrySdk.builder()
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()));
        if (tracerProvider != null) {
            builder.setTracerProvider(tracerProvider);
        }
        if (meterProvider != null) {
            builder.setMeterProvider(meterProvider);
        }
        if (loggerProvider != null) {
            builder.setLoggerProvider(loggerProvider);
        }
        try {
            GlobalOpenTelemetry.set(builder.build());
        } catch (RuntimeException e) {
            shutdownQuietly(tracerProvider);
            shutdownQuietly(meterProvider);
            shutdownQuietly(loggerProvider);
            throw e;
        }
        register(registeredTracerProvider);
        register(meterProvider);
        register(loggerProvider);
    }

    private static void shutdownQuietly(@Nullable Object provider) {
        if (provider == null) {
            return;
        }
        try {
            if (provider instanceof SdkTracerProvider sdk) {
                sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } else if (provider instanceof SdkMeterProvider sdk) {
                sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } else if (provider instanceof SdkLoggerProvider sdk) {
                sdk.shutdown().join(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (RuntimeException | Error e) {
            LOG.warn("a2at: otel provider shutdown after failed registration failed", e);
        }
    }

    /**
     * Effective sampler for the SDK-installed tracer provider (spec §12.5): the user sampler when
     * configured, otherwise {@code null} (keeps the SDK default). OTel Java never passes the
     * instrumentation scope to {@code Sampler.shouldSample} (2nd arg is the trace id), so scope
     * filtering cannot live in a sampler — see {@link #scopeAllowlistPermits}.
     */
    static @Nullable Sampler resolveSampler(A2ATObservabilityConfig config) {
        return config.sampler();
    }

    /**
     * Scope-allowlist gate at provider level (spec §12.5, OTel Java semantics): OTel Java never
     * hands the instrumentation scope name to {@code Sampler.shouldSample} (2nd arg is the trace
     * id), so a non-empty {@code scopeAllowlist} that excludes {@code a2at-observability} disables
     * the trace signal for SDK spans (always-off provider; meter/logger providers unaffected). A
     * list that includes the scope — or an empty/absent list — installs the tracer normally.
     */
    static boolean scopeAllowlistPermits(A2ATObservabilityConfig config) {
        List<String> allowlist = config.scopeAllowlist();
        if (allowlist == null || allowlist.isEmpty() || allowlist.contains(ObservabilityRuntime.SCOPE_NAME)) {
            return true;
        }
        LOG.warn("a2at: scope allowlist excludes a2at-observability; trace signal stays off for SDK spans");
        return false;
    }

    static Resource buildResource(A2ATObservabilityConfig config) {
        AttributesBuilder attributes = Attributes.builder();
        attributes.put(
                "service.name",
                config.serviceName() == null ? A2ATObservabilityConfig.DEFAULT_SERVICE_NAME : config.serviceName());
        String version = ObservabilitySetup.class.getPackage() == null
                ? null
                : ObservabilitySetup.class.getPackage().getImplementationVersion();
        attributes.put("service.version", version == null ? "dev" : version);
        if (config.resolveAgentRole() != null) {
            attributes.put("agent.role", config.resolveAgentRole());
        }
        return Resource.getDefault().merge(Resource.create(attributes.build()));
    }

    static Exporters buildExporters(A2ATObservabilityConfig config) {
        Exporters exporters = new Exporters();
        String endpoint = config.endpoint();
        if (endpoint == null) {
            boolean consoleEnabled = switchOn(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER);
            if (!consoleEnabled) {
                LOG.info("a2at: console exporter disabled and no OTLP endpoint; signals stay no-op");
                return exporters;
            }
            exporters.span = ConsoleExporters.spanExporter();
            exporters.metric = ConsoleExporters.metricExporter();
            exporters.log = ConsoleExporters.logRecordExporter();
            exporters.console = true;
            LOG.warn("a2at: no OTLP endpoint configured; using Console exporters (dev mode)");
            return exporters;
        }
        exporters.console = false;
        exporters.headers =
                resolveOtlpHeaders(config, System.getenv(A2ATObservabilityConfig.ENV_OTLP_HEADERS));
        if (!otlpExportersPresent(config.protocol())) {
            otlpUnavailable(exporters, config.protocol());
            return exporters;
        }
        try {
            if ("http/protobuf".equals(config.protocol())) {
                String base = endpoint.replaceAll("/$", "");
                OtlpHttpSpanExporterBuilder spanBuilder =
                        OtlpHttpSpanExporter.builder().setEndpoint(base + "/v1/traces");
                exporters.headers.forEach(spanBuilder::addHeader);
                exporters.span = spanBuilder.build();
                OtlpHttpMetricExporterBuilder metricBuilder =
                        OtlpHttpMetricExporter.builder().setEndpoint(base + "/v1/metrics");
                exporters.headers.forEach(metricBuilder::addHeader);
                exporters.metric = metricBuilder.build();
                OtlpHttpLogRecordExporterBuilder logBuilder =
                        OtlpHttpLogRecordExporter.builder().setEndpoint(base + "/v1/logs");
                exporters.headers.forEach(logBuilder::addHeader);
                exporters.log = logBuilder.build();
            } else {
                OtlpGrpcSpanExporterBuilder spanBuilder =
                        OtlpGrpcSpanExporter.builder().setEndpoint(endpoint);
                exporters.headers.forEach(spanBuilder::addHeader);
                exporters.span = spanBuilder.build();
                OtlpGrpcMetricExporterBuilder metricBuilder =
                        OtlpGrpcMetricExporter.builder().setEndpoint(endpoint);
                exporters.headers.forEach(metricBuilder::addHeader);
                exporters.metric = metricBuilder.build();
                OtlpGrpcLogRecordExporterBuilder logBuilder =
                        OtlpGrpcLogRecordExporter.builder().setEndpoint(endpoint);
                exporters.headers.forEach(logBuilder::addHeader);
                exporters.log = logBuilder.build();
            }
        } catch (LinkageError | RuntimeException e) {
            LOG.debug("a2at: OTLP exporter construction failed; applying console-misconfig protection", e);
            exporters.span = null;
            exporters.metric = null;
            exporters.log = null;
            otlpUnavailable(exporters, config.protocol());
        }
        return exporters;
    }

    private static void otlpUnavailable(Exporters exporters, String protocol) {
        if (explicitConsoleRequested()) {
            exporters.span = ConsoleExporters.spanExporter();
            exporters.metric = ConsoleExporters.metricExporter();
            exporters.log = ConsoleExporters.logRecordExporter();
            exporters.console = true;
            LOG.warn(
                    "a2at: OTLP {} exporter package unavailable; using Console exporters (A2AT_CONSOLE_EXPORTER)",
                    protocol);
            return;
        }
        LOG.warn(
                "a2at: OTLP {} exporter package unavailable; signals stay NoOp; set A2AT_CONSOLE_EXPORTER=true for dev console fallback",
                protocol);
    }

    private static boolean truthy(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "1", "true", "yes", "on" -> true;
            default -> false;
        };
    }

    private static boolean switchOn(String key) {
        String raw = System.getProperty(key, System.getenv(key));
        return raw == null || truthy(raw);
    }

    static final class Exporters {
        @Nullable
        SpanExporter span;

        @Nullable
        MetricExporter metric;

        @Nullable
        LogRecordExporter log;

        Map<String, String> headers = Map.of();

        boolean console;
    }
}
