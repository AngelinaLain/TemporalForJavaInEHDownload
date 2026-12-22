package com.checker.service.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface ComicContentWorkflow {
    @WorkflowMethod void analyzeComic(long gid, String runId);
}
