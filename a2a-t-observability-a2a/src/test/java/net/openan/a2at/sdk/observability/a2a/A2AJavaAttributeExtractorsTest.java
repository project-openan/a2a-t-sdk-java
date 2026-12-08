package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class A2AJavaAttributeExtractorsTest {

    @RegisterExtension
    static final OpenTelemetryExtension OTEL = OpenTelemetryExtension.create();

    private static final String NEGOTIATION_URI =
            "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Negotiation-T";

    private static final String INFORMATION_TEMPLATE_URI = "Negotiation-T/information-negotiation/propose/v1";

    private static Message message(Map<String, Object> metadata) {
        return Message.builder()
                .parts(List.of(new TextPart("ping")))
                .messageId("m-1").contextId("c-1").taskId("t-1")
                .metadata(metadata)
                .role(Message.Role.ROLE_AGENT)
                .build();
    }

    @Test
    void classifyStatusUpdateTerminalAndOtherKinds() {
        TaskStatusUpdateEvent status = TaskStatusUpdateEvent.builder()
                .taskId("t-1").contextId("c-1")
                .status(new TaskStatus(TaskState.TASK_STATE_COMPLETED))
                .build();
        var info = A2AJavaAttributeExtractors.classifyEvent(status);
        assertEquals("completed", info.kind());
        assertTrue(info.terminal());
        assertEquals("t-1", info.taskId());

        var artifact = A2AJavaAttributeExtractors.classifyEvent(TaskArtifactUpdateEvent.builder()
                .taskId("t-1").contextId("c-1")
                .artifact(Artifact.builder().artifactId("a-1").name("result").parts(List.of(new TextPart("res"))).build())
                .build());
        assertEquals("artifact", artifact.kind());
        assertEquals("result", artifact.artifactName());

        assertEquals("message", A2AJavaAttributeExtractors.classifyEvent(message(Map.of())).kind());
        assertTrue(A2AJavaAttributeExtractors.isNegotiationMessage(message(Map.of(NEGOTIATION_URI, "v1"))));
    }

    @Test
    void applyMessageAttributesWritesUnifiedKeySetOnBothSides() {
        var span = OTEL.getOpenTelemetry().getTracer("t").spanBuilder("x");
        A2AJavaAttributeExtractors.applyMessageAttributes(span, message(Map.of()));
        span.startSpan().end();
        var data = OTEL.getSpans().get(0);
        assertEquals("c-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("t-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("m-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_AGENT", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertEquals(1L, data.getAttributes().get(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(
                "gen_ai.agent.a2at.task.id"))); // a2at.task.id 所有权规则不变：该键仅由业务增强通道写入（spec §12.6）
    }

    /**
     * v1.2 §12.6 ruling flip: server entry spans now carry message_id/role too (a2a-java 1.5.1
     * extras server decorator parity); the a2at.task.id ownership rule from the Task 2 fix stays.
     */
    @Test
    void applyMessageAttributesServerSideGainsMessageIdAndRole() {
        var span = OTEL.getOpenTelemetry().getTracer("t").spanBuilder("y");
        A2AJavaAttributeExtractors.applyMessageAttributes(span, message(Map.of()));
        span.startSpan().end();
        var data = OTEL.getSpans().get(0);
        assertEquals("c-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("t-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals("m-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_AGENT", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(
                "gen_ai.agent.a2at.task.id"))); // serverSide 同样不发 a2at.task.id（该键由业务增强通道写入）
    }

    @Test
    void applyMessageAttributesAbsorbsNullInputs() {
        assertDoesNotThrow(() -> A2AJavaAttributeExtractors.applyMessageAttributes(null, message(Map.of())));
        assertDoesNotThrow(() -> A2AJavaAttributeExtractors.applyMessageAttributes(
                OTEL.getOpenTelemetry().getTracer("t").spanBuilder("n"), null));
    }

    @Test
    void extractTemplateUriPrefersExactKeyThenSuffixFallback() {
        assertEquals("Task-T/network-layer/private-line-complaint/v1",
                A2AJavaAttributeExtractors.extractTemplateUri(Map.of(
                        "templateUri", "Task-T/network-layer/private-line-complaint/v1")));
        assertEquals("Negotiation-T/target-negotiation/accept-reject/v1",
                A2AJavaAttributeExtractors.extractTemplateUri(Map.of(
                        "negotiationTemplateUri", "Negotiation-T/target-negotiation/accept-reject/v1")));
        assertEquals("Negotiation-T/feasibility-negotiation/propose/v1",
                A2AJavaAttributeExtractors.extractTemplateUri(Map.of(
                        "TEMPLATEURI", "Negotiation-T/feasibility-negotiation/propose/v1")));
    }

    @Test
    void extractTemplateUriRejectsEmptyNonStringAndAbsent() {
        assertNull(A2AJavaAttributeExtractors.extractTemplateUri(null));
        assertNull(A2AJavaAttributeExtractors.extractTemplateUri(Map.of()));
        assertNull(A2AJavaAttributeExtractors.extractTemplateUri(Map.<String, Object>of("templateUri", "")));
        assertNull(A2AJavaAttributeExtractors.extractTemplateUri(Map.<String, Object>of("templateUri", 42)));
        assertNull(A2AJavaAttributeExtractors.extractTemplateUri(Map.<String, Object>of("other", "value")));
        Map<String, Object> fallthrough = new LinkedHashMap<>();
        fallthrough.put("templateUri", "");
        fallthrough.put("xTemplateUri", INFORMATION_TEMPLATE_URI);
        assertEquals(INFORMATION_TEMPLATE_URI, A2AJavaAttributeExtractors.extractTemplateUri(fallthrough));
    }

    @Test
    void negotiationTypeFromTemplateUriMapsSegmentsAndRejectsOthers() {
        assertEquals("INFORMATION",
                A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(INFORMATION_TEMPLATE_URI));
        assertEquals("TARGET", A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(
                "Negotiation-T/target-negotiation/propose/v1"));
        assertEquals("FEASIBILITY", A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(
                "Negotiation-T/feasibility-negotiation/propose/v1"));
        assertEquals("INFORMATION", A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(
                "NEGOTIATION-T/INFORMATION-NEGOTIATION/PROPOSE/V1"));
        assertNull(A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(
                "Task-T/network-layer/private-line-complaint/v1"));
        assertNull(A2AJavaAttributeExtractors.negotiationTypeFromTemplateUri(null));
    }

    @Test
    void transportOfDelegates() {
        assertNull(A2AJavaAttributeExtractors.transportOf(new Object()));
        assertEquals("http_json", A2AJavaAttributeExtractors.transportOf(
                new A2AJavaAttributeExtractorsTestTransportStub()));
    }
}
