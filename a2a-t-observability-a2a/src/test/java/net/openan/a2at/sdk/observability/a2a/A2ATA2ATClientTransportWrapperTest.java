package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.ClientTransportConfig;
import org.a2aproject.sdk.spec.A2AClientException;
import org.a2aproject.sdk.spec.TaskQueryParams;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATA2ATClientTransportWrapperTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private final A2ATA2ATClientTransportWrapper wrapper = new A2ATA2ATClientTransportWrapper();
    private final ClientTransportConfig<ClientTransport> config = new ClientTransportConfig<ClientTransport>() { };

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build());
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void wrapReturnsDecoratorThatDelegatesWithObservation() throws A2AClientException {
        ClientTransport wrapped = wrapper.wrap(new ScriptedTransport(), config);

        assertInstanceOf(A2ATClientTransportDecorator.class, wrapped);
        wrapped.getTask(new TaskQueryParams("t-1"), null);

        assertEquals(1, exporter.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("GetTask")).count());
    }

    @Test
    void wrapIsIdempotentAndYieldsSingleDecoratorLayer() throws A2AClientException {
        ClientTransport once = wrapper.wrap(new ScriptedTransport(), config);
        ClientTransport twice = wrapper.wrap(once, config);

        assertTrue(twice instanceof A2ATClientTransportDecorator);
        twice.getTask(new TaskQueryParams("t-1"), null);

        assertEquals(1, exporter.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("GetTask")).count());
    }

    /**
     * The wrapper keeps the SPI default priority: the interface documents {@code 0} as the
     * default (higher values wrap earlier and end up outermost).
     */
    @Test
    void priorityKeepsInterfaceDefault() {
        assertEquals(0, wrapper.priority());
    }
}
