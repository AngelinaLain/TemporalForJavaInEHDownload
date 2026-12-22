package com.checker.service.workflow;

import com.checker.shared.Constants;
import com.checker.service.activity.archive.ComicContentActivity;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;

@WorkflowImpl(taskQueues = Constants.TASK_QUEUE)
public class ComicContentWorkflowImpl implements ComicContentWorkflow {
    private final ComicContentActivity activity = Workflow.newActivityStub(ComicContentActivity.class,
        ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofHours(24))
            .setHeartbeatTimeout(Duration.ofMinutes(6))
            .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());

    @Override public void analyzeComic(long gid, String runId) {
        activity.generateComicDraft(gid,runId);
    }
}
