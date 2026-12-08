package net.openan.a2at.sdk.observability.a2a;

import io.opentelemetry.api.metrics.LongHistogram;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.openan.a2at.sdk.observability.ObservabilityRuntime;

/** Lazy histogram cache for client-side metrics (shared meter scope a2at-observability/1.0.0). */
public final class A2AHistograms {

    private static final ConcurrentMap<String, LongHistogram> INSTRUMENTS = new ConcurrentHashMap<>();

    private A2AHistograms() {}

    public static LongHistogram histogram(String name, String unit, String description) {
        return INSTRUMENTS.computeIfAbsent(name, metricName -> ObservabilityRuntime.meter()
                .histogramBuilder(metricName)
                .setUnit(unit)
                .setDescription(description)
                .ofLongs()
                .build());
    }
}
