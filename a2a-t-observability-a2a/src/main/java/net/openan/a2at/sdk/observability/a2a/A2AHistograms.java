package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.metrics.DoubleHistogram;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;
import net.openan.a2at.sdk.observability.ObservabilitySetup;

/**
 * Lazy histogram cache for client-side metrics (shared meter scope a2at-observability/1.0.0).
 * Instruments are only cached once {@link ObservabilitySetup} is configured: a histogram created
 * from the no-op meter before auto-config would stay no-op forever, so until then every call
 * returns a throwaway instrument and caching begins with the first configured meter.
 */
public final class A2AHistograms {

    private static final ConcurrentMap<String, DoubleHistogram> INSTRUMENTS = new ConcurrentHashMap<>();

    private A2AHistograms() {}

    public static DoubleHistogram histogram(String name, String unit, String description) {
        if (!ObservabilitySetup.isConfigured()) {
            return ObservabilityRuntime.meter()
                    .histogramBuilder(name)
                    .setUnit(unit)
                    .setDescription(description)
                    .build();
        }
        return INSTRUMENTS.computeIfAbsent(name, metricName -> ObservabilityRuntime.meter()
                .histogramBuilder(metricName)
                .setUnit(unit)
                .setDescription(description)
                .build());
    }
}
