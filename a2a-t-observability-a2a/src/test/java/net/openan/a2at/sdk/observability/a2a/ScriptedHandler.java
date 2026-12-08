package net.openan.a2at.sdk.observability.a2a;

import java.util.concurrent.Flow;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksResult;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.TaskOperation;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.spec.CancelTaskParams;
import org.a2aproject.sdk.spec.DeleteTaskPushNotificationConfigParams;
import org.a2aproject.sdk.spec.EventKind;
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

class ScriptedHandler implements RequestHandler {

    @Override
    public EventKind onMessageSend(MessageSendParams params, ServerCallContext context) {
        return params.message();
    }

    @Override
    public Flow.Publisher<StreamingEventKind> onMessageSendStream(MessageSendParams params,
            ServerCallContext context) {
        return scriptedStream();
    }

    @Override
    public Flow.Publisher<StreamingEventKind> onSubscribeToTask(TaskIdParams params, ServerCallContext context) {
        return scriptedStream();
    }

    @Override
    public void authorizeTaskAccess(String taskId, ServerCallContext context, TaskOperation operation) {
    }

    private static Flow.Publisher<StreamingEventKind> scriptedStream() {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
                if (n <= 0) {
                    subscriber.onError(new IllegalArgumentException("non-positive request"));
                    return;
                }
                subscriber.onNext(TaskStatusUpdateEvent.builder()
                        .taskId("t-1").contextId("c-1")
                        .status(new TaskStatus(TaskState.TASK_STATE_WORKING)).build());
                subscriber.onNext(TaskStatusUpdateEvent.builder()
                        .taskId("t-1").contextId("c-1")
                        .status(new TaskStatus(TaskState.TASK_STATE_COMPLETED)).build());
                subscriber.onComplete();
            }

            @Override
            public void cancel() {
            }
        });
    }

    @Override public Task onGetTask(TaskQueryParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public ListTasksResult onListTasks(ListTasksParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public Task onCancelTask(CancelTaskParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public TaskPushNotificationConfig onCreateTaskPushNotificationConfig(
            TaskPushNotificationConfig params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public TaskPushNotificationConfig onGetTaskPushNotificationConfig(
            GetTaskPushNotificationConfigParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public ListTaskPushNotificationConfigsResult onListTaskPushNotificationConfigs(
            ListTaskPushNotificationConfigsParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }

    @Override public void onDeleteTaskPushNotificationConfig(
            DeleteTaskPushNotificationConfigParams params, ServerCallContext context) {
        throw new UnsupportedOperationException();
    }
}
