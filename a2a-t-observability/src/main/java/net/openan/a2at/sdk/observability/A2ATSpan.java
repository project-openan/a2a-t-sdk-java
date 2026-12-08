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

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Manual A2A-T span; try-with-resources + open(). Absorbs everything when trace is disabled. */
public final class A2ATSpan implements AutoCloseable {

    private final String name;
    private final SpanKind kind;
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private final List<SpanContext> pendingLinks = new ArrayList<>();
    private @Nullable Context parentContext;
    private @Nullable SpanContext parentFromTraceparent;
    private boolean parentTraceparentGiven;
    private @Nullable Span span;
    private @Nullable Scope scope;
    private boolean opened;
    private boolean closed;
    private boolean errorRecorded;

    public A2ATSpan(String name) {
        this(name, SpanKind.INTERNAL);
    }

    public A2ATSpan(String name, SpanKind kind) {
        this.name = name;
        this.kind = kind;
    }

    /** Sets the explicit parent context for {@link #open()}; conflicts with {@link #parentTraceparent(String)}. */
    public A2ATSpan context(Context parentContext) {
        if (parentTraceparentGiven) {
            throw new IllegalArgumentException("context and parentTraceparent are mutually exclusive");
        }
        this.parentContext = parentContext;
        return this;
    }

    /**
     * Continues the trace identified by a W3C traceparent. Invalid values are not rejected here;
     * {@link #open()} then falls back to the ambient parent. Conflicts with {@link #context(Context)}.
     */
    public A2ATSpan parentTraceparent(@Nullable String traceparent) {
        if (parentContext != null) {
            throw new IllegalArgumentException("context and parentTraceparent are mutually exclusive");
        }
        parentTraceparentGiven = true;
        parentFromTraceparent = TracePropagation.spanContextFromTraceparent(traceparent);
        return this;
    }

    public A2ATSpan setAttribute(String key, Object value) {
        if (span != null) {
            applyAttribute(span, key, value);
        } else {
            attributes.put(key, value);
        }
        return this;
    }

    public A2ATSpan addLink(A2ATSpan other) {
        SpanContext context = other == null ? null : other.spanContext();
        if (context == null || !context.isValid()) {
            return this;
        }
        if (span != null) {
            span.addLink(context);
        } else {
            pendingLinks.add(context);
        }
        return this;
    }

    /**
     * Links the span identified by a W3C traceparent: queued before {@link #open()}, attached while
     * recording, ignored after close or for invalid input. See {@link #addLinkTraceparent(String)}.
     */
    public A2ATSpan linkTraceparents(String... traceparents) {
        if (traceparents != null) {
            for (String traceparent : traceparents) {
                addLinkTraceparent(traceparent);
            }
        }
        return this;
    }

    /** Single-traceparent variant of {@link #linkTraceparents(String...)} usable at any lifecycle point. */
    public A2ATSpan addLinkTraceparent(@Nullable String traceparent) {
        SpanContext context = TracePropagation.spanContextFromTraceparent(traceparent);
        if (context == null) {
            return this;
        }
        if (!opened) {
            pendingLinks.add(context);
        } else if (span != null && span.isRecording()) {
            span.addLink(context);
        }
        return this;
    }

    /** Starts the span and makes it current; idempotent-guarded, absorbs when trace is off. */
    public A2ATSpan open() {
        if (opened) {
            throw new IllegalStateException("A2ATSpan is single-use; create a new instance for each span");
        }
        opened = true;
        if (!ObservabilityRuntime.isTraceEnabled()) {
            return this;
        }
        SpanBuilder builder = ObservabilityRuntime.tracer().spanBuilder(name).setSpanKind(kind);
        if (parentFromTraceparent != null) {
            builder.setParent(Context.root().with(Span.wrap(parentFromTraceparent)));
        } else if (parentContext != null) {
            builder.setParent(parentContext);
        }
        for (SpanContext link : pendingLinks) {
            builder.addLink(link);
        }
        span = builder.startSpan();
        attributes.forEach(this::applyOnSpan);
        scope = span.makeCurrent();
        return this;
    }

    private void applyOnSpan(String key, Object value) {
        if (span != null) {
            applyAttribute(span, key, value);
        }
    }

    private static void applyAttribute(Span target, String key, Object value) {
        if (value instanceof String s) {
            target.setAttribute(key, s);
        } else if (value instanceof Integer i) {
            target.setAttribute(key, i);
        } else if (value instanceof Long l) {
            target.setAttribute(key, l);
        } else if (value instanceof Boolean b) {
            target.setAttribute(key, b);
        } else if (value instanceof Double d) {
            target.setAttribute(key, d);
        } else {
            target.setAttribute(key, String.valueOf(value));
        }
    }

    public void recordError(Throwable error) {
        if (span == null || error == null) {
            return;
        }
        errorRecorded = true;
        span.recordException(error);
        span.setStatus(StatusCode.ERROR, String.valueOf(error.getMessage()));
    }

    public SpanContext spanContext() {
        return span != null ? span.getSpanContext() : SpanContext.getInvalid();
    }

    /** Read-only traceparent view; {@code null} before open or when the span context is invalid. */
    public @Nullable String traceparent() {
        return TracePropagation.traceparentFromSpanContext(spanContext());
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try (Scope restore = scope) {
            if (span != null && span.isRecording()) {
                if (!errorRecorded) {
                    span.setStatus(StatusCode.OK);
                }
                span.end();
            }
        }
    }
}
