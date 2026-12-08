package net.openan.a2at.sdk.observability.a2a;

/** Attribute keys and values mirroring a2a-java 1.5.1 {@code A2AObservabilityNames} verbatim. */
public final class A2AJavaAttributes {

    public static final String OP_OPERATION_NAME = "gen_ai.agent.a2a.operation.name";
    public static final String OP_TASK_ID = "gen_ai.agent.a2a.task_id";
    public static final String OP_CONTEXT_ID = "gen_ai.agent.a2a.context_id";
    public static final String OP_MESSAGE_ID = "gen_ai.agent.a2a.message_id";
    public static final String OP_ROLE = "gen_ai.agent.a2a.role";
    public static final String OP_EXTENSIONS = "gen_ai.agent.a2a.extensions";
    public static final String OP_PARTS_NUMBER = "gen_ai.agent.a2a.parts.number";
    public static final String OP_TRANSPORT = "gen_ai.agent.a2a.transport";
    public static final String OP_PROTOCOL_VERSION = "gen_ai.agent.a2a.protocol.version";
    public static final String OP_STATUS = "gen_ai.agent.a2a.status";
    public static final String OP_CONFIG_ID = "gen_ai.agent.a2a.config_id";
    public static final String OP_REQUEST = "gen_ai.agent.a2a.request";
    public static final String OP_RESPONSE = "gen_ai.agent.a2a.response";
    public static final String OP_STREAMING_EVENT = "gen_ai.agent.a2a.streaming-event";
    public static final String OP_TASK_STATUS_STATE = "gen_ai.agent.a2a.task.status.state";
    public static final String OP_ERROR_TYPE = "error.type";
    public static final String OP_ERROR_DELIVERY_FAILED = "delivery_failed";

    private A2AJavaAttributes() {}
}
