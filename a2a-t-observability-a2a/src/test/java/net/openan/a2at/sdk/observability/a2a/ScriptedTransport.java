package net.openan.a2at.sdk.observability.a2a;

import java.util.function.Consumer;
import org.a2aproject.sdk.client.transport.spi.ClientTransport;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksResult;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.CancelTaskParams;
import org.a2aproject.sdk.spec.EventKind;
import org.a2aproject.sdk.spec.GetExtendedAgentCardParams;
import org.a2aproject.sdk.spec.GetTaskPushNotificationConfigParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsParams;
import org.a2aproject.sdk.spec.ListTaskPushNotificationConfigsResult;
import org.a2aproject.sdk.spec.ListTasksParams;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.StreamingEventKind;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskIdParams;
import org.a2aproject.sdk.spec.TaskPushNotificationConfig;
import org.a2aproject.sdk.spec.TaskQueryParams;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.DeleteTaskPushNotificationConfigParams;

class ScriptedTransport implements ClientTransport {

    @Override
    public EventKind sendMessage(MessageSendParams params, ClientCallContext context) {
        return params.message();
    }

    @Override
    public void sendMessageStreaming(MessageSendParams params, Consumer<StreamingEventKind> onEvent,
            Consumer<Throwable> onError, ClientCallContext context) {
        onEvent.accept(TaskStatusUpdateEvent.builder()
                .taskId("t-1").contextId("c-1")
                .status(new TaskStatus(TaskState.TASK_STATE_WORKING)).build());
        onEvent.accept(TaskStatusUpdateEvent.builder()
                .taskId("t-1").contextId("c-1")
                .status(new TaskStatus(TaskState.TASK_STATE_COMPLETED)).build());
    }

    @Override
    public Task getTask(TaskQueryParams params, ClientCallContext context) {
        return null;
    }

    @Override
    public Task cancelTask(CancelTaskParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ListTasksResult listTasks(ListTasksParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public TaskPushNotificationConfig createTaskPushNotificationConfiguration(
            TaskPushNotificationConfig params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public TaskPushNotificationConfig getTaskPushNotificationConfiguration(
            GetTaskPushNotificationConfigParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ListTaskPushNotificationConfigsResult listTaskPushNotificationConfigurations(
            ListTaskPushNotificationConfigsParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void deleteTaskPushNotificationConfigurations(
            DeleteTaskPushNotificationConfigParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void subscribeToTask(TaskIdParams params, Consumer<StreamingEventKind> onEvent,
            Consumer<Throwable> onError, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public AgentCard getExtendedAgentCard(GetExtendedAgentCardParams params, ClientCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void close() {
    }

    @Override
    public String toString() {
        return "JSONRPCTransport";
    }
}
