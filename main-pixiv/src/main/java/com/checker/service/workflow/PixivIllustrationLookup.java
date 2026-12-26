package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Illustration;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.List;

@WorkflowInterface
public interface PixivIllustrationLookup {
    @WorkflowMethod
    List<Illustration> resolve(long novelId);
}
