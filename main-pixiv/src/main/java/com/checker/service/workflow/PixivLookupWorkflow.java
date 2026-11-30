package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.model.dto.PixivSearchFilterRequest;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivLookupWorkflow {
    @WorkflowMethod
    PixivCrawlActivity.SearchResult search(PixivSearchFilterRequest filter);
}
