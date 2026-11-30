package com.checker.common.temporal.pixiv;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/** Uses the existing main-service notification worker without depending on that module. */
@ActivityInterface
public interface PixivAlertActivity {
    @ActivityMethod(name = "SendEmailAlert")
    void sendEmailAlert(String subject, String content);
}
