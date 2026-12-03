package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;

@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivVerifyWorkflowImpl implements PixivVerifyWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final com.checker.service.activity.PixivLocalActivity local = Workflow.newActivityStub(
            com.checker.service.activity.PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(30)).build());
    @Override public PixivCrawlActivity.VerifyResult verify(long accountId) {
        var account = local.tokenForAccount(accountId);
        try {
            return crawl.verify(new PixivCrawlActivity.VerifyRequest(account.refreshToken()));
        } catch (ActivityFailure failure) {
            if (failure.getCause() instanceof ApplicationFailure app
                    && "IpBlockedException".equals(app.getType())) PixivIpAlert.notifyBlocked("账号验证");
            throw failure;
        }
    }
}
