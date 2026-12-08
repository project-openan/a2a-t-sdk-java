package net.openan.a2at.sdk.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Public API surface contract, mirroring the Python SDK's
 * {@code tests/observability/test_public_api.py} ("nothing more, nothing less").
 *
 * <p>Paths are resolved against the surefire default working directory (the module base dir);
 * the a2a subpackage lives in the sibling {@code a2a-t-observability-a2a} module.
 */
class ObservabilityPublicApiSurfaceTest {

    private static final Set<String> CORE_PACKAGE_SOURCES = Set.of(
            "package-info.java",
            "A2ATObservabilityConfig.java",
            "A2ATAttributes.java",
            "AttributeExtractors.java",
            "EventInfo.java",
            "ObservabilityRuntime.java",
            "A2ATSpan.java",
            "A2ATCurrentSpan.java",
            "CurrentSpans.java",
            "TracePropagation.java",
            "PayloadExtractor.java",
            "PayloadSanitizer.java",
            "LlmUsageStash.java",
            "LlmUsageStashHolder.java",
            "ObservabilityLLMClient.java",
            "MetricHistograms.java",
            "NegotiationMetrics.java",
            "ObservabilityLogs.java",
            "ConsoleExporters.java",
            "ObservabilitySetup.java",
            "OtelStatus.java",
            "SdkOperationSpans.java");

    private static final Set<String> A2A_PACKAGE_SOURCES = Set.of(
            "package-info.java",
            "A2AJavaAttributes.java",
            "A2AJavaAttributeExtractors.java",
            "A2ATStreamObserver.java",
            "A2AHistograms.java",
            "CallCore.java",
            "A2ATClientCalls.java",
            "A2ATClientCall.java",
            "A2ATClientTransportDecorator.java",
            "A2ATRequestHandlerDecorator.java",
            "A2ATAgentExecutorDecorator.java",
            "A2ATPushSenderDecorator.java",
            "A2ATPropagatingHttpClient.java",
            "A2ATA2ATClientTransportWrapper.java");

    @Test
    void corePackageExportsExactlyTheSpecifiedSources() throws IOException {
        assertEquals(CORE_PACKAGE_SOURCES, javaSources(
                Path.of("src", "main", "java", "net", "openan", "a2at", "sdk", "observability")));
    }

    @Test
    void a2aPackageExportsExactlyTheSpecifiedSources() throws IOException {
        assertEquals(A2A_PACKAGE_SOURCES, javaSources(Path.of("..", "a2a-t-observability-a2a",
                "src", "main", "java", "net", "openan", "a2at", "sdk", "observability", "a2a")));
    }

    @Test
    void internalHelpersStayPackagePrivateAndCoreApiStaysPublic() {
        assertFalse(Modifier.isPublic(MetricHistograms.class.getModifiers()));
        assertFalse(Modifier.isPublic(ConsoleExporters.class.getModifiers()));
        assertTrue(Modifier.isPublic(A2ATSpan.class.getModifiers()));
        assertTrue(Modifier.isPublic(ObservabilitySetup.class.getModifiers()));
        assertTrue(Modifier.isPublic(TracePropagation.class.getModifiers()));
    }

    private static Set<String> javaSources(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".java"))
                    .collect(Collectors.toSet());
        }
    }
}
