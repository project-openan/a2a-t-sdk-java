package net.openan.a2at.sdk.observability.a2a;

import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.ClientTransportConfig;
import org.a2aproject.sdk.client.transport.spi.ClientTransportWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Auto-decoration hook for a2a-java client transports, mirroring the Python SDK's
 * {@code register_client_factory}: every {@link ClientTransport} produced by the a2a-java client
 * is wrapped in an {@link A2ATClientTransportDecorator} that emits entry/event spans, injects and
 * extracts W3C trace context, records operation duration metrics and logs task traffic.
 *
 * <p>Register via
 * {@code META-INF/services/org.a2aproject.sdk.client.transport.spi.ClientTransportWrapper} so
 * a2a-java's {@code ServiceLoader} applies it automatically when clients are built. Wrapping is
 * best-effort: any failure falls back to the original undecorated transport so client
 * construction never breaks. The transport config parameter is intentionally unused —
 * observability behavior is controlled by {@link A2ATObservabilityConfig#fromEnv()}.
 *
 * <p>Priority is left at the interface default ({@code 0}).
 */
public final class A2ATA2ATClientTransportWrapper implements ClientTransportWrapper {

    private static final Logger LOG = LoggerFactory.getLogger("net.openan.a2at.sdk.observability.a2a");

    @Override
    public ClientTransport wrap(ClientTransport transport, ClientTransportConfig<?> config) {
        try {
            return new A2ATClientTransportDecorator(transport, A2ATObservabilityConfig.fromEnv());
        } catch (RuntimeException e) {
            LOG.warn("a2at: failed to decorate client transport; returning undecorated transport", e);
            return transport;
        }
    }
}
