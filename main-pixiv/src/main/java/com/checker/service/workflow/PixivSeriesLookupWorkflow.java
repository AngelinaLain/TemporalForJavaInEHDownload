package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Pixiv 系列章节查询工作流接口。
 */
@WorkflowInterface
public interface PixivSeriesLookupWorkflow {
    /**
     * 分页查询系列下的章节。
     *
     * @param seriesId  系列 ID
     * @param lastOrder 上一页最后一个章节序号，首页为空
     * @return 系列章节结果
     */
    @WorkflowMethod
    PixivCrawlActivity.SeriesResult series(long seriesId, Integer lastOrder);
}
