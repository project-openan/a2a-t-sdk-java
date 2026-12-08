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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class A2ATSpanTest {

    private static final String REMOTE_TRACE_ID = "0123456789abcdef0123456789abcdef";
    private static final String REMOTE_SPAN_ID = "0123456789abcdef";
    private static final String REMOTE_TP = "00-" + REMOTE_TRACE_ID + "-" + REMOTE_SPAN_ID + "-01";

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        GlobalOpenTelemetry.set(
                OpenTelemetrySdk.builder().setTracerProvider(provider).build());
    }

    @AfterEach
    void tearDown() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void tryWithResourcesEndsWithOk() {
        try (A2ATSpan span = new A2ATSpan("manual.op", SpanKind.INTERNAL)
                .setAttribute("k", "v")
                .open()) {
            span.setAttribute("k2", 2);
            assertNotNull(CurrentSpans.current());
            assertNotNull(CurrentSpans.current().traceId());
        }
        List<SpanData> ended = exporter.getFinishedSpanItems();
        assertEquals(1, ended.size());
        assertEquals("manual.op", ended.get(0).getName());
        assertEquals(
                io.opentelemetry.api.trace.StatusCode.OK,
                ended.get(0).getStatus().getStatusCode());
        assertEquals("v", ended.get(0).getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey("k")));
    }

    @Test
    void recordErrorEndsWithErrorAndException() {
        RuntimeException failure = new IllegalStateException("boom");
        try (A2ATSpan span = new A2ATSpan("manual.fail").open()) {
            span.recordError(failure);
        }
        SpanData data = exporter.getFinishedSpanItems().get(0);
        assertEquals(
                io.opentelemetry.api.trace.StatusCode.ERROR, data.getStatus().getStatusCode());
        assertFalse(data.getEvents().isEmpty());
        assertTrue(data.getStatus().getDescription().contains("boom"));
    }

    @Test
    void addLinkBeforeOpenCreatesLink() {
        try (A2ATSpan entry = new A2ATSpan("entry").open()) {
            try (A2ATSpan event = new A2ATSpan("event").addLink(entry).open()) {
                // linked at creation
            }
        }
        List<SpanData> ended = exporter.getFinishedSpanItems();
        SpanData event = ended.stream()
                .filter(d -> d.getName().equals("event"))
                .findFirst()
                .orElseThrow();
        assertEquals(1, event.getLinks().size());
        assertEquals(
                ended.stream()
                        .filter(d -> d.getName().equals("entry"))
                        .findFirst()
                        .orElseThrow()
                        .getSpanContext(),
                event.getLinks().get(0).getSpanContext());
    }

    @Test
    void singleUseAndClosedAbsorb() {
        A2ATSpan span = new A2ATSpan("once").open();
        assertThrows(IllegalStateException.class, span::open);
        span.close();
        span.close();
    }

    @Test
    void currentSpanNullOutsideAndValidInside() {
        assertNull(CurrentSpans.current());
        try (A2ATSpan span = new A2ATSpan("s").open()) {
            A2ATCurrentSpan current = CurrentSpans.current();
            assertNotNull(current);
            assertTrue(current.isValid());
            assertEquals(32, current.traceId().length());
            assertEquals(16, current.spanId().length());
            current.setAttribute("cur", "x");
            assertNotNull(current.traceparent());
            assertEquals(span.traceparent(), current.traceparent());
        }
    }

    @Test
    void parentTraceparentContinuesRemoteTrace() {
        try (A2ATSpan span = new A2ATSpan("continued").parentTraceparent(REMOTE_TP).open()) {
            assertEquals(REMOTE_TRACE_ID, span.spanContext().getTraceId());
        }
        SpanData ended = finished("continued");
        assertEquals(REMOTE_TRACE_ID, ended.getTraceId());
        assertEquals(REMOTE_SPAN_ID, ended.getParentSpanContext().getSpanId());
    }

    @Test
    void invalidParentTraceparentFallsBackToAmbient() {
        try (A2ATSpan ambient = new A2ATSpan("ambient").open()) {
            String ambientTraceId = ambient.spanContext().getTraceId();
            try (A2ATSpan child = new A2ATSpan("continued.bad")
                    .parentTraceparent("not-a-traceparent")
                    .open()) {
                assertEquals(ambientTraceId, child.spanContext().getTraceId());
            }
            assertEquals(
                    ambient.spanContext().getSpanId(),
                    finished("continued.bad").getParentSpanContext().getSpanId());
        }
    }

    @Test
    void parentTraceparentRejectsConflictWithContext() {
        A2ATSpan contextFirst = new A2ATSpan("conflict.ctx").context(Context.root());
        assertThrows(IllegalArgumentException.class, () -> contextFirst.parentTraceparent(REMOTE_TP));
        A2ATSpan traceparentFirst = new A2ATSpan("conflict.tp").parentTraceparent(REMOTE_TP);
        assertThrows(IllegalArgumentException.class, () -> traceparentFirst.context(Context.root()));
    }

    @Test
    void explicitContextSetsParent() {
        try (A2ATSpan ambient = new A2ATSpan("ambient").open()) {
            SpanContext parent = ambient.spanContext();
            try (A2ATSpan child = new A2ATSpan("continued.ctx")
                    .context(Context.root().with(Span.wrap(parent)))
                    .open()) {
                assertEquals(parent.getTraceId(), child.spanContext().getTraceId());
            }
            assertEquals(parent.getSpanId(), finished("continued.ctx").getParentSpanContext().getSpanId());
        }
    }

    @Test
    void linkTraceparentsQueueBeforeOpenAndIgnoreInvalid() {
        try (A2ATSpan entry = new A2ATSpan("entry").open()) {
            String entryTp = entry.traceparent();
            assertNotNull(entryTp);
            try (A2ATSpan child = new A2ATSpan("linked").linkTraceparents(entryTp, "bogus").open()) {
                // links queued at construction time
            }
            SpanData linked = finished("linked");
            assertEquals(1, linked.getLinks().size());
            assertEquals(
                    entry.spanContext().getSpanId(), linked.getLinks().get(0).getSpanContext().getSpanId());
            assertEquals(
                    entry.spanContext().getTraceId(), linked.getLinks().get(0).getSpanContext().getTraceId());
        }
    }

    @Test
    void addLinkTraceparentFollowsLifecycle() {
        try (A2ATSpan entry = new A2ATSpan("entry").open()) {
            String entryTp = entry.traceparent();
            assertNotNull(entryTp);

            A2ATSpan pending = new A2ATSpan("link.pending").addLinkTraceparent(entryTp).open();
            pending.close();

            A2ATSpan live = new A2ATSpan("link.live").open();
            live.addLinkTraceparent(entryTp);
            live.close();

            A2ATSpan ended = new A2ATSpan("link.ended").open();
            ended.close();
            ended.addLinkTraceparent(entryTp);

            A2ATSpan invalid = new A2ATSpan("link.invalid").addLinkTraceparent("bogus").open();
            invalid.close();
        }
        assertEquals(1, finished("link.pending").getLinks().size());
        assertEquals(1, finished("link.live").getLinks().size());
        assertEquals(0, finished("link.ended").getLinks().size());
        assertEquals(0, finished("link.invalid").getLinks().size());
    }

    @Test
    void traceparentIsReadOnlyViewOfSpanContext() {
        A2ATSpan span = new A2ATSpan("readout");
        assertNull(span.traceparent());
        try (A2ATSpan opened = span.open()) {
            SpanContext context = opened.spanContext();
            assertEquals(
                    "00-" + context.getTraceId() + "-" + context.getSpanId() + "-"
                            + (context.isSampled() ? "01" : "00"),
                    opened.traceparent());
        }
    }

    private SpanData finished(String name) {
        return exporter.getFinishedSpanItems().stream()
                .filter(data -> data.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
