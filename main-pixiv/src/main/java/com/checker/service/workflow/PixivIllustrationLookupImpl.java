package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.spring.boot.WorkflowImpl;
import java.util.List;

@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivIllustrationLookupImpl extends PixivImportSteps implements PixivIllustrationLookup {
    @Override public List<Illustration> resolve(long novelId) {
        return withAccount(token -> crawl.illustrations(new NovelRequest(novelId, token)));
    }
}
