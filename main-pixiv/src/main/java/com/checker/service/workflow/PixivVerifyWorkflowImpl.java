package com.checker.service.workflow;

import com.checker.temporal.pixiv.PixivCrawlActivity;
import com.checker.temporal.pixiv.PixivTasks;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;

@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivVerifyWorkflowImpl implements PixivVerifyWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(2))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    @Override public PixivCrawlActivity.VerifyResult verify(String refreshToken) {
        return crawl.verify(new PixivCrawlActivity.VerifyRequest(refreshToken));
    }
}
