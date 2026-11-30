package com.checker.service.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivImportWorkflow {
    @WorkflowMethod
    String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode);
}
