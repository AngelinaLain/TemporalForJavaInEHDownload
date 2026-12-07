package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.model.dto.PixivSearchFilterRequest;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Pixiv 关键词检索工作流接口。
 */
@WorkflowInterface
public interface PixivLookupWorkflow {
    /**
     * 按检索条件分页搜索作品。
     *
     * @param filter 检索条件
     * @return 检索结果
     */
    @WorkflowMethod
    PixivCrawlActivity.SearchResult search(PixivSearchFilterRequest filter);
}
