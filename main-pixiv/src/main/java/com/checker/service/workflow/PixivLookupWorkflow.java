package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivLookupWorkflow {
    @WorkflowMethod
    PixivCrawlActivity.SearchResult search(String keyword, String target, String sort, int offset);
}
