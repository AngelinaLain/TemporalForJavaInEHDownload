package com.checker.service.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Pixiv 作品导入工作流接口。
 */
@WorkflowInterface
public interface PixivImportWorkflow {
    /**
     * 导入单篇作品或整个系列。
     *
     * @param novelId          作品 ID
     * @param seriesId         系列 ID，系列导入时必填
     * @param collectionId     目标收藏夹主键，可为空
     * @param seriesImportMode 系列导入模式，取值 MERGED 或 SPLIT
     * @return 归档文件的最终路径
     */
    @WorkflowMethod
    String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode);
}
