package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivSeriesLookupWorkflow {
    @WorkflowMethod
    PixivCrawlActivity.SeriesResult series(long seriesId, Integer lastOrder);
}
