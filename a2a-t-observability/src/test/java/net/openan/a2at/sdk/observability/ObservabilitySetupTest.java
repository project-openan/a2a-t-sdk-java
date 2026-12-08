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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ObservabilitySetupTest {

    @BeforeEach
    void resetState() {
        GlobalOpenTelemetry.resetForTest();
        ObservabilitySetup.resetForTest();
        ObservabilitySetup.otlpPresentOverride = null;
        ObservabilitySetup.INSTALLED_PROVIDERS.clear();
        System.clearProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER);
    }

    @AfterEach
    void reset() {
        GlobalOpenTelemetry.resetForTest();
        ObservabilitySetup.resetForTest();
        ObservabilitySetup.otlpPresentOverride = null;
        ObservabilitySetup.shutdown();
        ObservabilitySetup.INSTALLED_PROVIDERS.clear();
        System.clearProperty("A2AT_OBSERVABILITY_ENABLED");
        System.clearProperty("OTEL_INSTRUMENTATION_A2AT_SDK_ENABLED");
        System.clearProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER);
    }

    @Test
    void consoleFallbackConfiguresAllThreeSignals() {
        GlobalOpenTelemetry.resetForTest();
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertTrue(ObservabilitySetup.isConfigured());
        assertTrue(GlobalOpenTelemetry.isSet());
        Span span = GlobalOpenTelemetry.getTracer("t").spanBuilder("s").startSpan();
        assertTrue(span.isRecording());
        span.end();
    }

    @Test
    void consoleFallbackRegistersW3CPropagator() {
        GlobalOpenTelemetry.resetForTest();
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertTrue(ObservabilitySetup.isConfigured());
        List<String> fields = new ArrayList<>();
        GlobalOpenTelemetry.getPropagators().getTextMapPropagator().fields().forEach(fields::add);
        assertTrue(fields.contains("traceparent"), "propagator fields: " + fields);
    }

    @Test
    void existingGlobalProviderIsRespected() {
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().build());
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertFalse(ObservabilitySetup.isConfigured());
    }

    @Test
    void disabledSkipsEverything() {
        System.setProperty("OTEL_INSTRUMENTATION_A2AT_SDK_ENABLED", "false");
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertFalse(ObservabilitySetup.isConfigured());
        assertFalse(ObservabilityRuntime.isEnabled());
    }

    @Test
    void otlpHeadersParseSkipsBadPairs() {
        Map<String, String> parsed =
                ObservabilitySetup.parseOtlpHeaders("a=1,bad,x= ,c=3,=4,d=, e =5");
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("a", "1");
        expected.put("x", "");
        expected.put("c", "3");
        expected.put("d", "");
        expected.put("e", "5");
        assertEquals(expected, parsed);
        assertTrue(ObservabilitySetup.parseOtlpHeaders(null).isEmpty());
        assertTrue(ObservabilitySetup.parseOtlpHeaders("   ").isEmpty());
        assertTrue(ObservabilitySetup.parseOtlpHeaders("no-equals,,=").isEmpty());
    }

    @Test
    void otlpHeadersExplicitConfigBeatsEnv() {
        A2ATObservabilityConfig explicit = A2ATObservabilityConfig.builder()
                .otlpHeaders(Map.of("k", "cfg"))
                .build();
        assertEquals(Map.of("k", "cfg"), ObservabilitySetup.resolveOtlpHeaders(explicit, "k=env"));
        assertEquals(
                Map.of("k", "env"),
                ObservabilitySetup.resolveOtlpHeaders(A2ATObservabilityConfig.fromEnv(), "k=env, badpair"));
        assertTrue(ObservabilitySetup.resolveOtlpHeaders(A2ATObservabilityConfig.fromEnv(), null)
                .isEmpty());
    }

    @Test
    void buildExportersCarriesResolvedHeadersIntoOtlpPath() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .endpoint("http://collector:4318")
                .protocol("http/protobuf")
                .otlpHeaders(Map.of("x-h", "v"))
                .build();
        ObservabilitySetup.Exporters exporters = ObservabilitySetup.buildExporters(config);
        assertEquals(Map.of("x-h", "v"), exporters.headers);
        assertFalse(exporters.console);
        assertNotNull(exporters.span);
        assertNotNull(exporters.metric);
        assertNotNull(exporters.log);
    }

    @Test
    void otlpHeadersReachTheCollectorOverHttp() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicReference<String> seen = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        server.createContext("/v1/traces", exchange -> {
            seen.set(exchange.getRequestHeaders().getFirst("x-a2at-test"));
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1);
            latch.countDown();
        });
        server.start();
        try {
            A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                    .endpoint("http://localhost:" + server.getAddress().getPort())
                    .protocol("http/protobuf")
                    .otlpHeaders(Map.of("x-a2at-test", "yes"))
                    .metricEnabled(false)
                    .logEnabled(false)
                    .build();
            ObservabilitySetup.ensureConfigured(config);
            assertTrue(ObservabilitySetup.isConfigured());
            GlobalOpenTelemetry.getTracer("e1").spanBuilder("s").startSpan().end();
            assertTrue(ObservabilitySetup.flush(5), "flush should report success");
            assertTrue(latch.await(10, TimeUnit.SECONDS), "collector should receive the export");
            assertEquals("yes", seen.get(), "custom otlp header must reach the collector");
        } finally {
            ObservabilitySetup.shutdown();
            server.stop(0);
        }
    }

    @Test
    void setupConfigCarriesExplicitProtocolAndServiceName() {
        A2ATObservabilityConfig config =
                ObservabilitySetup.setupConfig("http://localhost:4318", "setup-svc", "http/protobuf");
        assertEquals("setup-svc", config.serviceName());
        assertEquals("http/protobuf", config.protocol());
        assertEquals("http://localhost:4318", config.endpoint());
        A2ATObservabilityConfig chained =
                ObservabilitySetup.setupConfig("http://collector:4317", null, null);
        assertEquals("grpc", chained.protocol());
        assertEquals(A2ATObservabilityConfig.DEFAULT_SERVICE_NAME, chained.serviceName());
    }

    @Test
    void setupAppliesExplicitProtocolToEndToEnd() {
        ObservabilitySetup.setup("http://localhost:4318", "setup-svc", "http/protobuf");
        assertTrue(ObservabilitySetup.isConfigured());
        assertTrue(ObservabilitySetup.otelStatus().configured());
        assertEquals(3, ObservabilitySetup.INSTALLED_PROVIDERS.size());
        assertTrue(ObservabilitySetup.flush(5));
        ObservabilitySetup.shutdown();
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
    }

    @Test
    void buildResourceCarriesServiceName() {
        assertEquals(
                "setup-svc",
                ObservabilitySetup.buildResource(
                                A2ATObservabilityConfig.builder().serviceName("setup-svc").build())
                        .getAttribute(AttributeKey.stringKey("service.name")));
        assertEquals(
                A2ATObservabilityConfig.DEFAULT_SERVICE_NAME,
                ObservabilitySetup.buildResource(A2ATObservabilityConfig.fromEnv())
                        .getAttribute(AttributeKey.stringKey("service.name")));
    }

    @Test
    void setupWithoutProtocolParamStillConfigures() {
        ObservabilitySetup.setup("http://localhost:4317", null);
        assertTrue(ObservabilitySetup.isConfigured());
        OtelStatus status = ObservabilitySetup.otelStatus();
        assertTrue(status.configured());
        assertEquals("sdk", status.providerOwner());
    }

    @Test
    void flushAndShutdownAreSafeWhenNothingConfigured() {
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
        assertTrue(ObservabilitySetup.flush());
        assertTrue(ObservabilitySetup.flush(1));
        ObservabilitySetup.shutdown();
        ObservabilitySetup.shutdown();
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
    }

    @Test
    void configureRegistersProvidersAndShutdownClearsRegistry() {
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertTrue(ObservabilitySetup.isConfigured());
        assertEquals(3, ObservabilitySetup.INSTALLED_PROVIDERS.size());
        assertTrue(ObservabilitySetup.flush(5));
        ObservabilitySetup.shutdown();
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
        ObservabilitySetup.shutdown();
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
    }

    @Test
    void flushAndShutdownTolerateForeignRegistryEntries() {
        ObservabilitySetup.INSTALLED_PROVIDERS.add(new Object());
        assertTrue(ObservabilitySetup.flush(1));
        ObservabilitySetup.shutdown();
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
    }

    @Test
    void otelStatusCoversFourStates() {
        OtelStatus absent = ObservabilitySetup.statusFor(false, false, false);
        assertFalse(absent.configured());
        assertEquals("opentelemetry not installed", absent.reason());
        assertEquals("none", absent.providerOwner());

        OtelStatus sdk = ObservabilitySetup.statusFor(true, true, true);
        assertTrue(sdk.configured());
        assertEquals("sdk auto-configured", sdk.reason());
        assertEquals("sdk", sdk.providerOwner());

        OtelStatus user = ObservabilitySetup.statusFor(true, false, true);
        assertFalse(user.configured());
        assertEquals("user-installed provider detected; auto-config skipped", user.reason());
        assertEquals("user", user.providerOwner());

        OtelStatus none = ObservabilitySetup.statusFor(true, false, false);
        assertFalse(none.configured());
        assertEquals("not yet configured", none.reason());
        assertEquals("none", none.providerOwner());
    }

    @Test
    void otelStatusReflectsLiveState() {
        OtelStatus fresh = ObservabilitySetup.otelStatus();
        assertFalse(fresh.configured());
        assertEquals("not yet configured", fresh.reason());
        assertEquals("none", fresh.providerOwner());

        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        OtelStatus configured = ObservabilitySetup.otelStatus();
        assertTrue(configured.configured());
        assertEquals("sdk auto-configured", configured.reason());
        assertEquals("sdk", configured.providerOwner());

        GlobalOpenTelemetry.resetForTest();
        ObservabilitySetup.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().build());
        OtelStatus user = ObservabilitySetup.otelStatus();
        assertFalse(user.configured());
        assertEquals("user-installed provider detected; auto-config skipped", user.reason());
        assertEquals("user", user.providerOwner());
    }

    @Test
    void endpointWithMissingOtlpStaysNoOpUnlessConsoleExplicit() {
        ObservabilitySetup.otlpPresentOverride = false;
        A2ATObservabilityConfig config =
                A2ATObservabilityConfig.builder().endpoint("http://collector:4317").build();

        ObservabilitySetup.Exporters exporters = ObservabilitySetup.buildExporters(config);
        assertNull(exporters.span);
        assertNull(exporters.metric);
        assertNull(exporters.log);
        assertFalse(exporters.console);

        System.setProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER, "true");
        exporters = ObservabilitySetup.buildExporters(config);
        assertNotNull(exporters.span);
        assertNotNull(exporters.metric);
        assertNotNull(exporters.log);
        assertTrue(exporters.console);

        System.setProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER, "false");
        exporters = ObservabilitySetup.buildExporters(config);
        assertNull(exporters.span);
        assertFalse(exporters.console);
    }

    @Test
    void explicitConsoleRequestRequiresExplicitTruthySwitch() {
        System.clearProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER);
        assertFalse(ObservabilitySetup.explicitConsoleRequested());
        System.setProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER, "yes");
        assertTrue(ObservabilitySetup.explicitConsoleRequested());
        System.setProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER, "junk");
        assertFalse(ObservabilitySetup.explicitConsoleRequested());
        System.setProperty(A2ATObservabilityConfig.ENV_CONSOLE_EXPORTER, "1");
        assertTrue(ObservabilitySetup.explicitConsoleRequested());
    }

    @Test
    void masterSwitchOffKeepsMetricsAndFacadesNoOp() {
        System.setProperty("OTEL_INSTRUMENTATION_A2AT_SDK_ENABLED", "false");
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
        assertFalse(ObservabilitySetup.isConfigured());
        assertFalse(GlobalOpenTelemetry.isSet());
        OtelStatus status = ObservabilitySetup.otelStatus();
        assertFalse(status.configured());
        assertEquals("none", status.providerOwner());
        Span span = GlobalOpenTelemetry.getOrNoop().getTracer("t").spanBuilder("s").startSpan();
        assertFalse(span.isRecording());
        span.end();
        NegotiationMetrics.reportRounds("negotiation", "accept", 2);
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.isEmpty());
    }

    @Test
    void resolveSamplerReturnsNullWhenNeitherScopeNorSamplerConfigured() {
        assertNull(ObservabilitySetup.resolveSampler(A2ATObservabilityConfig.fromEnv()));
    }

    @Test
    void resolveSamplerPassesUserSamplerThroughUnwrapped() {
        Sampler sampler = Sampler.alwaysOff();
        assertSame(sampler, ObservabilitySetup.resolveSampler(
                A2ATObservabilityConfig.builder().sampler(sampler).build()));
    }

    @Test
    void scopeAllowlistPermitsOnlyWhenScopeListedOrEmpty() {
        assertTrue(ObservabilitySetup.scopeAllowlistPermits(A2ATObservabilityConfig.fromEnv()));
        assertTrue(ObservabilitySetup.scopeAllowlistPermits(A2ATObservabilityConfig.builder()
                .scopeAllowlist(List.of("a2at-observability")).build()));
        assertFalse(ObservabilitySetup.scopeAllowlistPermits(A2ATObservabilityConfig.builder()
                .scopeAllowlist(List.of("some-other-scope")).build()));
        assertTrue(ObservabilitySetup.scopeAllowlistPermits(A2ATObservabilityConfig.builder()
                .scopeAllowlist(List.of()).build()));
    }

    @Test
    void setupAppliesUserSamplerToEndToEnd() {
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.builder()
                .sampler(Sampler.alwaysOff())
                .build());
        assertTrue(ObservabilitySetup.isConfigured());
        Span span = GlobalOpenTelemetry.getTracer("t").spanBuilder("s").startSpan();
        assertFalse(span.isRecording());
        span.end();
    }

    @Test
    void setupSkipsTracerProviderWhenScopeAllowlistExcludesA2atScope() {
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.builder()
                .scopeAllowlist(List.of("some-other-scope"))
                .build());
        assertTrue(ObservabilitySetup.isConfigured());
        assertTrue(GlobalOpenTelemetry.isSet());
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.stream()
                        .noneMatch(p -> p instanceof SdkTracerProvider),
                "tracer provider must not be installed when the allowlist excludes a2at-observability");
        Span span = ObservabilityRuntime.tracer().spanBuilder("s").startSpan();
        assertFalse(span.isRecording());
        span.end();
    }

    @Test
    void setupKeepsTracerProviderWhenScopeAllowlistIncludesA2atScope() {
        ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.builder()
                .scopeAllowlist(List.of("a2at-observability"))
                .sampler(Sampler.alwaysOn())
                .build());
        assertTrue(ObservabilitySetup.isConfigured());
        assertTrue(ObservabilitySetup.INSTALLED_PROVIDERS.stream()
                        .anyMatch(p -> p instanceof SdkTracerProvider),
                "tracer provider must be installed when the allowlist includes a2at-observability");
        Span span = ObservabilityRuntime.tracer().spanBuilder("s").startSpan();
        assertTrue(span.isRecording());
        span.end();
    }
}
