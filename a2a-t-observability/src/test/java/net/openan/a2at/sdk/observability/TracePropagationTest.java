package net.openan.a2at.sdk.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TracePropagationTest {

    private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
    private static final String SPAN_ID = "0123456789abcdef";
    private static final String SAMPLED_TP = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";

    @AfterEach
    void reset() {
        System.clearProperty(ObservabilityRuntime.ENV_MASTER);
    }

    @Test
    void spanContextFromTraceparentParsesStrictFormat() {
        SpanContext context = TracePropagation.spanContextFromTraceparent(SAMPLED_TP);
        assertNotNull(context);
        assertEquals(TRACE_ID, context.getTraceId());
        assertEquals(SPAN_ID, context.getSpanId());
        assertTrue(context.isSampled());
        assertFalse(context.isRemote());
    }

    @Test
    void spanContextFromTraceparentAcceptsUnsampledFlags() {
        SpanContext context = TracePropagation.spanContextFromTraceparent(
                "00-" + TRACE_ID + "-" + SPAN_ID + "-00");
        assertNotNull(context);
        assertFalse(context.isSampled());
    }

    @Test
    void spanContextFromTraceparentRejectsInvalidInputs() {
        List<String> invalid = List.of(
                "",
                "not-a-traceparent",
                "ff-" + TRACE_ID + "-" + SPAN_ID + "-01",
                "00-00000000000000000000000000000000-" + SPAN_ID + "-01",
                "00-" + TRACE_ID + "-0000000000000000-01",
                "00-" + TRACE_ID + "-" + SPAN_ID + "-0g",
                "00-" + TRACE_ID.toUpperCase(Locale.ROOT) + "-" + SPAN_ID + "-01",
                "00-" + TRACE_ID.substring(1) + "-" + SPAN_ID + "-01",
                "00-" + TRACE_ID + "-0" + SPAN_ID + "-01",
                "00-" + TRACE_ID + "-" + SPAN_ID,
                "00-" + TRACE_ID + "-" + SPAN_ID + "-01-extra",
                " 00-" + TRACE_ID + "-" + SPAN_ID + "-01");
        for (String traceparent : invalid) {
            assertNull(TracePropagation.spanContextFromTraceparent(traceparent), traceparent);
        }
        assertNull(TracePropagation.spanContextFromTraceparent(null));
    }

    @Test
    void spanContextFromTraceparentReturnsNullWhenOtelDisabled() {
        System.setProperty(ObservabilityRuntime.ENV_MASTER, "false");
        assertNull(TracePropagation.spanContextFromTraceparent(SAMPLED_TP));
    }

    @Test
    void traceparentFromSpanContextRoundtrips() {
        SpanContext parsed = TracePropagation.spanContextFromTraceparent(SAMPLED_TP);
        assertNotNull(parsed);
        assertEquals(SAMPLED_TP, TracePropagation.traceparentFromSpanContext(parsed));
    }

    @Test
    void traceparentFromSpanContextUsesActualSampledFlag() {
        SpanContext sampled =
                SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault());
        assertEquals(
                "00-" + TRACE_ID + "-" + SPAN_ID + "-01", TracePropagation.traceparentFromSpanContext(sampled));
        SpanContext unsampled =
                SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault());
        assertEquals(
                "00-" + TRACE_ID + "-" + SPAN_ID + "-00", TracePropagation.traceparentFromSpanContext(unsampled));
        assertNull(TracePropagation.traceparentFromSpanContext(null));
        assertNull(TracePropagation.traceparentFromSpanContext(SpanContext.getInvalid()));
    }

    @Test
    void contextFromTraceparentWrapsParsedContext() {
        Context context = TracePropagation.contextFromTraceparent(SAMPLED_TP);
        assertNotNull(context);
        SpanContext wrapped = Span.fromContext(context).getSpanContext();
        assertEquals(TRACE_ID, wrapped.getTraceId());
        assertEquals(SPAN_ID, wrapped.getSpanId());
        assertNull(TracePropagation.contextFromTraceparent("bogus"));
        assertNull(TracePropagation.contextFromTraceparent(null));
    }

    @Test
    void coerceParentContextUnifiesStringSpanContextAndContext() {
        assertNull(TracePropagation.coerceParentContext(null));

        Context fromString = TracePropagation.coerceParentContext(SAMPLED_TP);
        assertNotNull(fromString);
        assertEquals(SPAN_ID, Span.fromContext(fromString).getSpanContext().getSpanId());
        assertNull(TracePropagation.coerceParentContext("bogus"));

        SpanContext spanContext =
                SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault());
        Context fromSpanContext = TracePropagation.coerceParentContext(spanContext);
        assertEquals(TRACE_ID, Span.fromContext(fromSpanContext).getSpanContext().getTraceId());
        assertEquals(SPAN_ID, Span.fromContext(fromSpanContext).getSpanContext().getSpanId());

        Context existing = Context.root();
        assertSame(existing, TracePropagation.coerceParentContext(existing));
    }
}
