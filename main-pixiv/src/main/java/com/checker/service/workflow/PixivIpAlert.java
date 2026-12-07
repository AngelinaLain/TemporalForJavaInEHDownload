package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivAlertActivity;
import com.checker.shared.Constants;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;

/**
 * 通过主服务已有的通知队列发送不含凭证的告警。
 */
final class PixivIpAlert {
    private PixivIpAlert() { }

    /**
     * 发送 Pixiv IP 封禁告警邮件。
     *
     * @param operation 触发封禁的业务操作名称
     */
    static void notifyBlocked(String operation) {
        PixivAlertActivity alerts = Workflow.newActivityStub(PixivAlertActivity.class,
                ActivityOptions.newBuilder().setTaskQueue(Constants.TASK_QUEUE)
                        .setStartToCloseTimeout(Duration.ofSeconds(30))
                        .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(2).build()).build());
        try {
            alerts.sendEmailAlert("Pixiv IP 封禁告警", operation + "任务 " + Workflow.getInfo().getWorkflowId()
                    + " 收到 Pixiv 403/IP 封禁响应，已终止。请检查 Pixiv 专用代理。本文不包含账号凭证。");
        } catch (ActivityFailure notificationFailure) {
            Workflow.getLogger(PixivIpAlert.class).error("Pixiv IP alert delivery failed", notificationFailure);
        }
    }
}
