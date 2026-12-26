package com.checker.service.workflow;

import com.checker.service.activity.PixivLocalActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.model.dto.PixivSearchFilterRequest;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;

/**
 * Pixiv 关键词检索工作流实现，按限流与凭证过期情况轮换账号。
 */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivLookupWorkflowImpl implements PixivLookupWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE).setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(30)).build());

    /**
     * 按检索条件分页搜索作品。
     *
     * @param filter 检索条件
     * @return 检索结果
     * @throws ApplicationFailure 重试耗尽仍无可用账号时抛出
     */
    @Override
    public PixivCrawlActivity.SearchResult search(PixivSearchFilterRequest filter) {
        for (int attempt = 0; attempt < 10; attempt++) {
            PixivLocalActivity.Selection account = local.selectAccount();
            try {
                return crawl.search(new PixivCrawlActivity.SearchRequest(filter.keyword(), filter.searchTarget(),
                        filter.sort(), filter.offset(), filter.tags(), filter.authorId(), filter.authorName(),
                        account.refreshToken(), filter.options()));
            } catch (ActivityFailure failure) {
                String type = failure.getCause() instanceof ApplicationFailure app ? app.getType() : "";
                if ("RateLimitException".equals(type)) local.rateLimited(account.accountId());
                else if ("TokenExpiredException".equals(type)) local.expired(account.accountId());
                else {
                    if ("IpBlockedException".equals(type)) PixivIpAlert.notifyBlocked("检索");
                    throw failure;
                }
                Workflow.sleep(Duration.ofSeconds(Math.min(120, 5L << attempt)));
            }
        }
        throw ApplicationFailure.newNonRetryableFailure("无可用 Pixiv 账号", "AccountsExhausted");
    }
}
