package net.openan.a2at.sdk.observability.a2a;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class A2AJavaAttributesTest {

    @Test
    void keysMatchA2AJava151Verbatim() {
        assertEquals("gen_ai.agent.a2a.operation.name", A2AJavaAttributes.OP_OPERATION_NAME);
        assertEquals("gen_ai.agent.a2a.transport", A2AJavaAttributes.OP_TRANSPORT);
        assertEquals("gen_ai.agent.a2a.protocol.version", A2AJavaAttributes.OP_PROTOCOL_VERSION);
        assertEquals("gen_ai.agent.a2a.streaming-event", A2AJavaAttributes.OP_STREAMING_EVENT);
        assertEquals("gen_ai.agent.a2a.task.status.state", A2AJavaAttributes.OP_TASK_STATUS_STATE);
        assertEquals("gen_ai.agent.a2a.task_id", A2AJavaAttributes.OP_TASK_ID);
        assertEquals("gen_ai.agent.a2a.context_id", A2AJavaAttributes.OP_CONTEXT_ID);
        assertEquals("gen_ai.agent.a2a.message_id", A2AJavaAttributes.OP_MESSAGE_ID);
        assertEquals("gen_ai.agent.a2a.role", A2AJavaAttributes.OP_ROLE);
        assertEquals("gen_ai.agent.a2a.extensions", A2AJavaAttributes.OP_EXTENSIONS);
        assertEquals("gen_ai.agent.a2a.parts.number", A2AJavaAttributes.OP_PARTS_NUMBER);
        assertEquals("gen_ai.agent.a2a.status", A2AJavaAttributes.OP_STATUS);
        assertEquals("gen_ai.agent.a2a.config_id", A2AJavaAttributes.OP_CONFIG_ID);
        assertEquals("gen_ai.agent.a2a.request", A2AJavaAttributes.OP_REQUEST);
        assertEquals("gen_ai.agent.a2a.response", A2AJavaAttributes.OP_RESPONSE);
        assertEquals("error.type", A2AJavaAttributes.OP_ERROR_TYPE);
        assertEquals("delivery_failed", A2AJavaAttributes.OP_ERROR_DELIVERY_FAILED);
    }
}
