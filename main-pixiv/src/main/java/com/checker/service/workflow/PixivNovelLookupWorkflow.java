package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Pixiv 作品 ID 精确查询工作流接口。
 */
@WorkflowInterface
public interface PixivNovelLookupWorkflow {
    /**
     * 按作品 ID 查询作品元数据。
     *
     * @param novelId 作品 ID
     * @return 作品元数据
     */
    @WorkflowMethod
    PixivCrawlActivity.Novel lookup(long novelId);
}
