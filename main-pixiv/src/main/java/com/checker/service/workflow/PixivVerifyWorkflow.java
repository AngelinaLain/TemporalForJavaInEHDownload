package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Pixiv 账号凭证验证工作流接口。
 */
@WorkflowInterface
public interface PixivVerifyWorkflow {
    /**
     * 验证指定账号的 token 是否可用。
     *
     * @param accountId 账号主键
     * @return 验证结果
     */
    @WorkflowMethod
    PixivCrawlActivity.VerifyResult verify(long accountId);
}
