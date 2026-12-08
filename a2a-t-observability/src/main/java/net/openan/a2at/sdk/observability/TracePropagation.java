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
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** W3C TraceContext propagation over plain header maps. */
public final class TracePropagation {

    public static final String TRACEPARENT_HEADER = "traceparent";

    /**
     * Strict W3C traceparent shape: version {@code 00}, 32-hex trace id, 16-hex span id, 2-hex
     * flags, whole-string lowercase match. Unlike propagator extraction this makes version and
     * all-zero-id violations rejectable.
     */
    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$");

    private static final TextMapSetter<Map<String, String>> SETTER = (carrier, key, value) -> {
        if (carrier != null) {
            carrier.put(key, value);
        }
    };
    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public @Nullable String get(@Nullable Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private TracePropagation() {}

    public static void inject(Map<String, String> headers) {
        if (headers == null || !ObservabilityRuntime.isEnabled()) {
            return;
        }
        GlobalOpenTelemetry.getOrNoop()
                .getPropagators()
                .getTextMapPropagator()
                .inject(Context.current(), headers, SETTER);
    }

    public static void inject(Map<String, String> headers, Context context) {
        if (headers == null || context == null || !ObservabilityRuntime.isEnabled()) {
            return;
        }
        GlobalOpenTelemetry.getOrNoop().getPropagators().getTextMapPropagator().inject(context, headers, SETTER);
    }

    public static @Nullable Context extract(@Nullable Map<String, String> headers) {
        if (headers == null || !ObservabilityRuntime.isEnabled()) {
            return null;
        }
        Map<String, String> lowered = new HashMap<>();
        headers.forEach((key, value) -> lowered.put(key.toLowerCase(Locale.ROOT), value));
        Context extracted = GlobalOpenTelemetry.getOrNoop()
                .getPropagators()
                .getTextMapPropagator()
                .extract(Context.root(), lowered, GETTER);
        return Span.fromContext(extracted).getSpanContext().isValid() ? extracted : null;
    }

    /**
     * Strict W3C traceparent parse: version {@code 00}, non-zero 32-hex trace id, non-zero 16-hex
     * span id, 2-hex flags; any violation or observability disabled yields {@code null}.
     *
     * <p>Deliberate Java choice: unlike the Python port (remote parents), the result is built with
     * {@link SpanContext#create}, i.e. local {@code is_remote=false} semantics; it serves as a
     * parent hint for continuation, not as an extracted remote context.
     */
    public static @Nullable SpanContext spanContextFromTraceparent(@Nullable String traceparent) {
        if (traceparent == null || !ObservabilityRuntime.isEnabled()) {
            return null;
        }
        var matcher = TRACEPARENT_PATTERN.matcher(traceparent);
        if (!matcher.matches()) {
            return null;
        }
        String traceId = matcher.group(1);
        String spanId = matcher.group(2);
        if (isAllZero(traceId) || isAllZero(spanId)) {
            return null;
        }
        TraceFlags flags = TraceFlags.fromByte((byte) Integer.parseInt(matcher.group(3), 16));
        return SpanContext.create(traceId, spanId, flags, TraceState.getDefault());
    }

    /**
     * Formats a valid span context as {@code 00-traceId-spanId-flags}; the flags segment reflects
     * the actual sampled state ("01"/"00"). Invalid or null input yields {@code null}.
     */
    public static @Nullable String traceparentFromSpanContext(@Nullable SpanContext context) {
        if (context == null || !context.isValid()) {
            return null;
        }
        return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-"
                + (context.isSampled() ? "01" : "00");
    }

    /** Wraps the parsed traceparent as a parent {@link Context}; invalid input yields {@code null}. */
    public static @Nullable Context contextFromTraceparent(@Nullable String traceparent) {
        SpanContext parsed = spanContextFromTraceparent(traceparent);
        return parsed == null ? null : Context.root().with(Span.wrap(parsed));
    }

    /**
     * Normalizes a parent value: {@code null} to null; {@link String} through
     * {@link #contextFromTraceparent(String)}; {@link SpanContext} wrapped as
     * {@code Context.root().with(Span.wrap(...))}; anything else returned as-is (assumed Context).
     */
    public static @Nullable Context coerceParentContext(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String traceparent) {
            return contextFromTraceparent(traceparent);
        }
        if (value instanceof SpanContext spanContext) {
            return Context.root().with(Span.wrap(spanContext));
        }
        return (Context) value;
    }

    private static boolean isAllZero(String id) {
        for (int i = 0; i < id.length(); i++) {
            if (id.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
