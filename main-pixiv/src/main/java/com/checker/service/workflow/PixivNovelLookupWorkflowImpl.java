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

/**
 * 作品 ID 精确查询实现，沿用与关键词检索相同的账号故障转移策略。
 */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivNovelLookupWorkflowImpl implements PixivNovelLookupWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(30)).build());

    /**
     * 按作品 ID 查询作品元数据。
     *
     * @param novelId 作品 ID
     * @return 作品元数据
     * @throws ApplicationFailure 重试耗尽仍无可用账号时抛出
     */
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
        throw ApplicationFailure.newNonRetryableFailure("无可用 Pixiv 账号", "AccountsExhausted");
    }
}
