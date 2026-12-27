package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;

@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivDeepLookupImpl extends PixivImportSteps implements PixivDeepLookup {
    @Override public IllustrationLayout compare(long novelId, String batchId, boolean repair, boolean details) {
        var account = local.selectAccount();
        try {
            return crawl.compareIllustrations(new LayoutRequest(novelId, account.refreshToken(), batchId, repair, details));
        } catch (ActivityFailure failure) {
            if (failure.getCause() instanceof ApplicationFailure app) {
                switch (app.getType()) {
                    case "RateLimitException" -> local.rateLimited(account.accountId());
                    case "TokenExpiredException" -> local.expired(account.accountId());
                    case "IpBlockedException" -> PixivIpAlert.notifyBlocked("插图深度检查");
                }
            }
            // A maintenance batch yields instead of rotating accounts on throttling.
            throw failure;
        }
    }
}
