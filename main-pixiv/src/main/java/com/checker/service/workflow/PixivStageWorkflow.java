package com.checker.service.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.List;

@WorkflowInterface
public interface PixivStageWorkflow {
    @WorkflowMethod
    void stage(String parentRunId, List<Long> ids);
}
