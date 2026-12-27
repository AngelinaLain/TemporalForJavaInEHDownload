package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.IllustrationLayout;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivDeepLookup {
    @WorkflowMethod
    IllustrationLayout compare(long novelId, String batchId, boolean repair, boolean details);
}
