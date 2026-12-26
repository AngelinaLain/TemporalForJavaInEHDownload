package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.StageRequest;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import java.util.List;

@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivStageWorkflowImpl extends PixivImportSteps implements PixivStageWorkflow {
    @Override
    public void stage(String parentRunId, List<Long> ids) {
        for (long id : ids) {
            long saved = withAccount(token -> crawl.stageChapter(new StageRequest(parentRunId, id, token)));
            if (saved != id)
                throw ApplicationFailure.newNonRetryableFailure("章节暂存回执不匹配", "InvalidChapter");
        }
    }
}
