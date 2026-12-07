package com.checker.model.dto.notification;

/**
 * 记录通知触发时的工作流身份与时间，供异步发信时展示，避免把发送时间误当任务结束时间。
 *
 * @param workflowId 工作流 ID，可为空
 * @param runId 本次运行 ID，可为空
 * @param triggeredAt 通知触发时间，Unix 毫秒时间戳
 */
public record NotificationContext(String workflowId, String runId, long triggeredAt) {
    /**
     * 以当前时间创建不带工作流身份的上下文。
     *
     * @return 仅含触发时间的通知上下文
     */
    public static NotificationContext now() {
        return new NotificationContext(null, null, System.currentTimeMillis());
    }
}
