package com.checker.common.temporal.pixiv;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/** 复用主服务既有的通知 worker，同时避免本模块直接依赖 main-service。 */
@ActivityInterface
public interface PixivAlertActivity {
    /**
     * 发送一封提醒邮件。
     *
     * @param subject 邮件主题
     * @param content 邮件正文
     */
    @ActivityMethod(name = "SendEmailAlert")
    void sendEmailAlert(String subject, String content);
}
