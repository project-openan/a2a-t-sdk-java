package net.openan.a2at.sdk.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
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
}
