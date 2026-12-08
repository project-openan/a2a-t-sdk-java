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
import org.jspecify.annotations.Nullable;

/** Read/append view of the active span. */
public final class A2ATCurrentSpan {
    private final Span span;

    A2ATCurrentSpan(Span span) {
        this.span = span;
    }

    public String traceId() {
        return span.getSpanContext().getTraceId();
    }

    public String spanId() {
        return span.getSpanContext().getSpanId();
    }

    public boolean isValid() {
        return span.getSpanContext().isValid();
    }

    /** Read-only traceparent of the active span; {@code null} when the span context is invalid. */
    public @Nullable String traceparent() {
        return TracePropagation.traceparentFromSpanContext(span.getSpanContext());
    }

    public void setAttribute(String key, Object value) {
        span.setAttribute(key, String.valueOf(value));
    }
}
