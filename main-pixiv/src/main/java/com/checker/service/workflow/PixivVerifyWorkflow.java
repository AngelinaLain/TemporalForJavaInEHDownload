package com.checker.service.workflow;

import com.checker.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface PixivVerifyWorkflow {
    @WorkflowMethod
    PixivCrawlActivity.VerifyResult verify(String refreshToken);
}
