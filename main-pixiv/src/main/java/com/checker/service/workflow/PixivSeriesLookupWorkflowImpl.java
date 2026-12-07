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
 * Pixiv 系列章节查询工作流实现，按限流与凭证过期情况轮换账号。
 */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivSeriesLookupWorkflowImpl implements PixivSeriesLookupWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(30)).build());

    /**
     * 分页查询系列下的章节。
     *
     * @param seriesId  系列 ID
     * @param lastOrder 上一页最后一个章节序号，首页为空
     * @return 系列章节结果
     * @throws ApplicationFailure 重试耗尽仍无可用账号时抛出
     */
    @Override public PixivCrawlActivity.SeriesResult series(long seriesId, Integer lastOrder) {
        for (int attempt = 0; attempt < 10; attempt++) {
            PixivLocalActivity.Selection account = local.selectAccount();
            try {
                return crawl.fetchSeries(new PixivCrawlActivity.SeriesRequest(seriesId, lastOrder, account.refreshToken()));
            } catch (ActivityFailure failure) {
                String type = failure.getCause() instanceof ApplicationFailure app ? app.getType() : "";
                if ("RateLimitException".equals(type)) local.rateLimited(account.accountId());
                else if ("TokenExpiredException".equals(type)) local.expired(account.accountId());
                else {
                    if ("IpBlockedException".equals(type)) PixivIpAlert.notifyBlocked("系列订阅");
                    throw failure;
                }
                Workflow.sleep(Duration.ofSeconds(Math.min(120, 5L << attempt)));
            }
        }
        throw ApplicationFailure.newNonRetryableFailure("无可用 Pixiv 账号", "AccountsExhausted");
    }
}
