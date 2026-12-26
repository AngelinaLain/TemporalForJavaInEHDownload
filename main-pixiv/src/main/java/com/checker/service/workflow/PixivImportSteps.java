package com.checker.service.workflow;

import com.checker.service.activity.PixivLocalActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.function.Function;

abstract class PixivImportSteps {
    /** 爬取 Pixiv 的活动存根。 */
    final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE)
                    .setStartToCloseTimeout(Duration.ofMinutes(30))
                    // Account change is a workflow decision; do not retry the same token in an activity.
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    /** 读写作品元数据的本地活动存根。 */
    final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());

    /**
     * 在账号池内选择账号执行请求，并按异常类型回写账号状态。
     *
     * @param request 以 refresh token 为参数的请求函数
     * @param <T>     请求返回值类型
     * @return 请求结果
     */
    final <T> T withAccount(Function<String, T> request) {
        for (int attempt = 0; attempt < 20; attempt++) {
            PixivLocalActivity.Selection account;
            try {
                account = local.selectAccount();
            } catch (ActivityFailure unavailable) {
                if (!(unavailable.getCause() instanceof ApplicationFailure failure) ||
                        !failure.getType().endsWith("NoAvailablePixivAccountException")) throw unavailable;
                Workflow.sleep(Duration.ofMinutes(5));
                continue;
            }
            try {
                return request.apply(account.refreshToken());
            } catch (ActivityFailure failure) {
                String type = failure.getCause() instanceof ApplicationFailure app ? app.getType() : "";
                switch (type) {
                    case "RateLimitException" -> local.rateLimited(account.accountId());
                    case "TokenExpiredException" -> local.expired(account.accountId());
                    case "IpBlockedException" -> {
                        PixivIpAlert.notifyBlocked("导入");
                        throw failure;
                    }
                    default -> throw failure;
                }
                Workflow.sleep(Duration.ofSeconds(Math.min(300, 5L << Math.min(attempt, 6))));
            }
        }
        throw ApplicationFailure.newNonRetryableFailure("重试后仍无可用 Pixiv 账号", "AccountsExhausted");
    }

}
