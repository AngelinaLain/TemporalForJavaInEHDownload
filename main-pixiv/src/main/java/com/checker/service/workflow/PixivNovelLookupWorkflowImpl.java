package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.service.activity.PixivLocalActivity;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;

/** Exact-ID metadata lookup follows the same account failover policy as text search. */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivNovelLookupWorkflowImpl implements PixivNovelLookupWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(30)).build());

    @Override public PixivCrawlActivity.Novel lookup(long novelId) {
        for (int attempt = 0; attempt < 10; attempt++) {
            PixivLocalActivity.Selection account = local.selectAccount();
            try {
                return crawl.lookupNovel(new PixivCrawlActivity.NovelRequest(novelId, account.refreshToken()));
            } catch (ActivityFailure failure) {
                String type = failure.getCause() instanceof ApplicationFailure app ? app.getType() : "";
                if ("RateLimitException".equals(type)) local.rateLimited(account.accountId());
                else if ("TokenExpiredException".equals(type)) local.expired(account.accountId());
                else {
                    if ("IpBlockedException".equals(type)) PixivIpAlert.notifyBlocked("单篇 ID 检索");
                    throw failure;
                }
                Workflow.sleep(Duration.ofSeconds(Math.min(120, 5L << attempt)));
            }
        }
        throw ApplicationFailure.newNonRetryableFailure("No available Pixiv account", "AccountsExhausted");
    }
}
