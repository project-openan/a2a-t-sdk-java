package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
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
    void applyMessageAttributesWritesDoubleKeysAndClientOnly() {
        var span = OTEL.getOpenTelemetry().getTracer("t").spanBuilder("x");
        A2AJavaAttributeExtractors.applyMessageAttributes(span, message(Map.of()), true);
        span.startSpan().end();
        var data = OTEL.getSpans().get(0);
        assertEquals("c-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("m-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertEquals("ROLE_AGENT", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertEquals(1L, data.getAttributes().get(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(
                "gen_ai.agent.a2at.task.id"))); // clientSide 不发 a2at.task.id（该键由业务增强通道写入）
    }

    @Test
    void applyMessageAttributesServerSideKeepsA2AKeysOnly() {
        var span = OTEL.getOpenTelemetry().getTracer("t").spanBuilder("y");
        A2AJavaAttributeExtractors.applyMessageAttributes(span, message(Map.of()), false);
        span.startSpan().end();
        var data = OTEL.getSpans().get(0);
        assertEquals("c-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_CONTEXT_ID)));
        assertEquals("t-1", data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_TASK_ID)));
        assertEquals(1L, data.getAttributes().get(AttributeKey.longKey(A2AJavaAttributes.OP_PARTS_NUMBER)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_MESSAGE_ID)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(A2AJavaAttributes.OP_ROLE)));
        assertNull(data.getAttributes().get(AttributeKey.stringKey(
                "gen_ai.agent.a2at.task.id"))); // serverSide 同样不发 a2at.task.id（该键由业务增强通道写入）
    }

    @Test
    void transportOfDelegates() {
        assertNull(A2AJavaAttributeExtractors.transportOf(new Object()));
        assertEquals("http_json", A2AJavaAttributeExtractors.transportOf(
                new A2AJavaAttributeExtractorsTestTransportStub()));
    }
}
