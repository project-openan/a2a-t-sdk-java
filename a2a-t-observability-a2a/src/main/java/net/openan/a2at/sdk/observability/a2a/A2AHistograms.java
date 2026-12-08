package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.metrics.DoubleHistogram;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;

/** Lazy histogram cache for client-side metrics (shared meter scope a2at-observability/1.0.0). */
public final class A2AHistograms {

    private static final ConcurrentMap<String, DoubleHistogram> INSTRUMENTS = new ConcurrentHashMap<>();

    private A2AHistograms() {}

    public static DoubleHistogram histogram(String name, String unit, String description) {
        return INSTRUMENTS.computeIfAbsent(name, metricName -> ObservabilityRuntime.meter()
                .histogramBuilder(metricName)
                .setUnit(unit)
                .setDescription(description)
                .build());
    }
}
