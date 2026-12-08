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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

class A2ATObservabilityConfigTest {

    @Test
    void defaultsMatchSpec() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.fromEnv();
        assertTrue(config.enabled());
        assertTrue(config.traceEnabled());
        assertTrue(config.metricEnabled());
        assertTrue(config.logEnabled());
        assertEquals("grpc", config.protocol());
        assertEquals(A2ATObservabilityConfig.DEFAULT_PAYLOAD_LOG_MAX_LENGTH, config.payloadLogMaxLength());
        assertFalse(config.payloadLogEnabled());
    }

    @Test
    void mapValuesBeatDefaults() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.fromMap(Map.of(
                "A2AT_OBSERVABILITY_ENABLED", "false",
                "A2AT_TRACE_ENABLED", "false",
                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://collector:4318",
                "A2AT_EXPORTER_PROTOCOL", "http",
                "A2AT_SERVICE_NAME", "svc",
                "A2AT_LOGS_PAYLOAD_ENABLED", "TRUE",
                "A2AT_LOGS_PAYLOAD_MAX_LENGTH", "128"));
        assertFalse(config.enabled());
        assertFalse(config.traceEnabled());
        assertTrue(config.metricEnabled());
        assertEquals("http/protobuf", config.protocol());
        assertEquals("http://collector:4318", config.endpoint());
        assertEquals("svc", config.serviceName());
        assertTrue(config.payloadLogEnabled());
        assertEquals(128, config.payloadLogMaxLength());
    }

    @Test
    void invalidProtocolFallsBackToGrpcAndInvalidIntFallsBackToDefault() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.fromMap(
                Map.of("A2AT_EXPORTER_PROTOCOL", "udp", "A2AT_LOGS_PAYLOAD_MAX_LENGTH", "abc"));
        assertEquals("grpc", config.protocol());
        assertEquals(4096, config.payloadLogMaxLength());
    }

    @Test
    void builderBeatsMap() {
        A2ATObservabilityConfig config =
                A2ATObservabilityConfig.fromMap(Map.of("A2AT_SERVICE_NAME", "from-map")).toBuilder()
                        .serviceName("explicit")
                        .taskTypeRegex("")
                        .build();
        assertEquals("explicit", config.serviceName());
        assertEquals("", config.taskTypeRegex());
    }

    @Test
    void otlpHeadersOnlyViaBuilderNeverFromEnv() {
        assertNull(A2ATObservabilityConfig.fromEnv().otlpHeaders());
        A2ATObservabilityConfig explicit = A2ATObservabilityConfig.builder()
                .otlpHeaders(Map.of("authorization", "Bearer token", "x-tenant", "acme"))
                .build();
        assertEquals(Map.of("authorization", "Bearer token", "x-tenant", "acme"), explicit.otlpHeaders());
        assertEquals(explicit.otlpHeaders(), explicit.toBuilder().build().otlpHeaders());
    }

    @Test
    void otlpHeadersBuilderDefendsAgainstMutation() {
        Map<String, String> mutable = new LinkedHashMap<>();
        mutable.put("k", "v");
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().otlpHeaders(mutable).build();
        mutable.put("injected", "nope");
        assertEquals(Map.of("k", "v"), config.otlpHeaders());
        assertThrows(UnsupportedOperationException.class, () -> config.otlpHeaders().put("x", "y"));
    }

    @Test
    void protocolChainFallsBackToOtelVariable() {
        assertEquals(
                "http/protobuf",
                A2ATObservabilityConfig.fromMap(Map.of("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf"))
                        .protocol());
    }

    @Test
    void protocolChainA2ATKeyBeatsOtelVariable() {
        assertEquals(
                "grpc",
                A2ATObservabilityConfig.fromMap(Map.of(
                                "A2AT_EXPORTER_PROTOCOL", "grpc",
                                "OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf"))
                        .protocol());
    }

    @Test
    void resolveProtocolExplicitBeatsA2ATBeatsOtel() {
        assertEquals("grpc", A2ATObservabilityConfig.resolveProtocol(null, null, null));
        assertEquals("http/protobuf", A2ATObservabilityConfig.resolveProtocol(null, null, "http/protobuf"));
        assertEquals("grpc", A2ATObservabilityConfig.resolveProtocol(null, "grpc", "http/protobuf"));
        assertEquals("http/protobuf", A2ATObservabilityConfig.resolveProtocol(" http/protobuf ", "grpc", null));
        assertEquals("grpc", A2ATObservabilityConfig.resolveProtocol("udp", null, null));
    }

    @Test
    void eventSpanEnabledDefaultsTrueAndEnvCanDisableIt() {
        assertTrue(A2ATObservabilityConfig.fromEnv().eventSpanEnabled());
        assertFalse(A2ATObservabilityConfig.fromMap(Map.of(
                A2ATObservabilityConfig.ENV_EVENT_SPAN_ENABLED, "false")).eventSpanEnabled());
        assertTrue(A2ATObservabilityConfig.fromMap(Map.of(
                A2ATObservabilityConfig.ENV_EVENT_SPAN_ENABLED, "true")).eventSpanEnabled());
        assertFalse(A2ATObservabilityConfig.fromMap(Map.of(
                A2ATObservabilityConfig.ENV_EVENT_SPAN_ENABLED, "false")).toBuilder().build()
                .eventSpanEnabled());
    }

    @Test
    void invokeSpanFilterDefaultsToCreateWhenAbsent() {
        assertTrue(A2ATObservabilityConfig.fromEnv().invokeSpanFilter("SendMessage", Map.of("k", "v")));
        assertTrue(A2ATObservabilityConfig.fromEnv().invokeSpanFilter("SendMessage", null));
    }

    @Test
    void invokeSpanFilterReceivesOperationAndDefensiveSnapshot() {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("k", "v");
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> seen = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, snapshot) -> {
                    names.add(name);
                    seen.add(snapshot);
                    return false;
                })
                .build();
        assertFalse(config.invokeSpanFilter("SendMessage", attrs));
        assertEquals("SendMessage", names.get(0));
        assertEquals(1, seen.size());
        assertNotSame(attrs, seen.get(0));
        assertEquals(Map.of("k", "v"), seen.get(0));
        attrs.put("injected", "nope");
        assertEquals(Map.of("k", "v"), seen.get(0));
    }

    @Test
    void invokeSpanFilterExceptionDefaultsToCreate() {
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .spanFilter((name, attrs) -> {
                    throw new IllegalStateException("boom");
                })
                .build();
        assertTrue(config.invokeSpanFilter("SendMessage", Map.of()));
        assertTrue(config.invokeSpanFilter("SendMessage", null));
    }

    @Test
    void scopeAllowlistAndSamplerBuildersCarryThroughDefensively() {
        List<String> mutable = new ArrayList<>(List.of("a2at-observability"));
        Sampler sampler = Sampler.alwaysOff();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .scopeAllowlist(mutable)
                .sampler(sampler)
                .build();
        assertEquals(List.of("a2at-observability"), config.scopeAllowlist());
        assertSame(sampler, config.sampler());
        mutable.add("nope");
        assertEquals(List.of("a2at-observability"), config.scopeAllowlist());
        assertThrows(UnsupportedOperationException.class, () -> config.scopeAllowlist().add("x"));
        assertNull(A2ATObservabilityConfig.fromEnv().scopeAllowlist());
        assertNull(A2ATObservabilityConfig.fromEnv().sampler());
        assertNull(A2ATObservabilityConfig.fromEnv().spanFilter());
    }

    @Test
    void attributeProviderDefaultsToNullAndCarriesThroughBuilder() {
        assertNull(A2ATObservabilityConfig.fromEnv().attributeProvider());
        BiFunction<String, Map<String, Object>, Map<String, Object>> provider = (name, attrs) -> Map.of();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder().attributeProvider(provider).build();
        assertSame(provider, config.attributeProvider());
        assertSame(provider, config.toBuilder().build().attributeProvider());
    }

    @Test
    void invokeAttributeProviderReturnsNullWhenAbsent() {
        assertNull(A2ATObservabilityConfig.fromEnv().invokeAttributeProvider("SendMessage", Map.of("k", "v")));
        assertNull(A2ATObservabilityConfig.fromEnv().invokeAttributeProvider("SendMessage", null));
    }

    @Test
    void invokeAttributeProviderReceivesDefensiveSnapshotAndReturnsEntries() {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("k", "v");
        List<String> names = new ArrayList<>();
        List<Map<String, Object>> seen = new ArrayList<>();
        A2ATObservabilityConfig config = A2ATObservabilityConfig.builder()
                .attributeProvider((name, snapshot) -> {
                    names.add(name);
                    seen.add(snapshot);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("custom.thing", 7);
                    return out;
                })
                .build();
        Map<String, Object> result = config.invokeAttributeProvider("SendMessage", attrs);
        assertEquals("SendMessage", names.get(0));
        assertEquals(1, seen.size());
        assertNotSame(attrs, seen.get(0));
        assertEquals(Map.of("k", "v"), seen.get(0));
        attrs.put("injected", "nope");
        assertEquals(Map.of("k", "v"), seen.get(0));
        assertEquals(Map.of("custom.thing", 7), result);
        assertEquals(Map.of("custom.thing", 7), config.invokeAttributeProvider("SendMessage", null));
    }

    @Test
    void invokeAttributeProviderSwallowsExceptionsAndNonMapReturns() {
        A2ATObservabilityConfig throwing = A2ATObservabilityConfig.builder()
                .attributeProvider((name, attrs) -> {
                    throw new IllegalStateException("boom");
                })
                .build();
        assertNull(throwing.invokeAttributeProvider("SendMessage", Map.of("k", "v")));

        @SuppressWarnings("unchecked")
        BiFunction<String, Map<String, Object>, Map<String, Object>> raw =
                (BiFunction<String, Map<String, Object>, Map<String, Object>>) (BiFunction) (name, attrs) -> "not-a-map";
        A2ATObservabilityConfig nonMap = A2ATObservabilityConfig.builder().attributeProvider(raw).build();
        assertNull(nonMap.invokeAttributeProvider("SendMessage", Map.of("k", "v")));
    }
}
