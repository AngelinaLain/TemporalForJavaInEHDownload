package com.checker.service;

import com.checker.manager.account.PixivAccountManager;
import com.checker.manager.account.PixivOAuthManager;
import com.checker.model.dto.PixivAccountRequest;
import com.checker.model.dto.PixivOAuthStartRequest;
import com.checker.model.dto.PixivOAuthCompleteRequest;
import com.checker.model.vo.PixivAccountView;
import com.checker.model.vo.PixivOAuthStartView;
import com.checker.service.workflow.PixivVerifyWorkflow;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import org.springframework.stereotype.Service;
import java.util.List;

/**
 * Pixiv 账号服务，负责账号的增删改查、OAuth 授权与 token 校验。
 *
 * <p>账号校验通过 Temporal 工作流执行，失败时按异常类型回写账号状态。</p>
 */
@Service
public class PixivAccountService {
    private final PixivAccountManager accounts;
    private final PixivOAuthManager oauth;
    private final WorkflowClient workflows;

    /**
     * 构造账号服务。
     *
     * @param accounts  账号数据管理器
     * @param oauth     OAuth 授权管理器
     * @param workflows Temporal 工作流客户端
     */
    public PixivAccountService(PixivAccountManager accounts, PixivOAuthManager oauth, WorkflowClient workflows) {
        this.accounts = accounts; this.oauth = oauth; this.workflows = workflows;
    }

    /**
     * 查询全部 Pixiv 账号。
     *
     * @return 账号视图列表，按数据层默认顺序返回
     */
    public List<PixivAccountView> list() { return accounts.list().stream().map(PixivAccountView::of).toList(); }

    /**
     * 新增 Pixiv 账号。
     *
     * @param request 账号信息，priority 为空时默认 10，enabled 为空时默认启用
     * @return 新建账号的视图
     */
    public PixivAccountView create(PixivAccountRequest request) {
        return PixivAccountView.of(accounts.save(null, request.accountName(), request.refreshToken(),
                request.priority() == null ? 10 : request.priority(), request.enabled() == null || request.enabled()));
    }

    /**
     * 修改 Pixiv 账号。
     *
     * @param id      账号主键
     * @param request 账号信息，refreshToken 为空表示保持不变
     * @return 修改后的账号视图
     */
    public PixivAccountView update(long id, PixivAccountRequest request) {
        return PixivAccountView.of(accounts.save(id, request.accountName(), request.refreshToken(),
                request.priority() == null ? 10 : request.priority(), request.enabled() == null || request.enabled()));
    }

    /**
     * 删除 Pixiv 账号。
     *
     * @param id 账号主键
     */
    public void delete(long id) { accounts.delete(id); }

    /**
     * 发起 Pixiv OAuth 授权流程。
     *
     * @param request 授权发起参数，accountId 非空时先校验账号存在
     * @return 授权跳转地址与 state
     */
    public PixivOAuthStartView startOAuth(PixivOAuthStartRequest request) {
        if (request.accountId() != null) accounts.get(request.accountId());
        return oauth.start(request);
    }

    /**
     * 完成 Pixiv OAuth 授权并保存账号。
     *
     * @param request 授权回调参数，包含 state 与授权码
     * @return 保存后的账号视图
     */
    public PixivAccountView completeOAuth(PixivOAuthCompleteRequest request) {
        PixivOAuthManager.AuthorizedAccount authorization = oauth.complete(request.state(), request.authorizationCode());
        var account = accounts.save(authorization.accountId(), authorization.accountName(),
                authorization.refreshToken(), authorization.priority(), authorization.enabled());
        accounts.verified(account.getId(), authorization.userId(), authorization.userName());
        return PixivAccountView.of(accounts.get(account.getId()));
    }
    /**
     * 通过 Temporal 工作流校验账号 token 是否有效。
     *
     * @param id 账号主键
     * @return 校验通过后的账号视图
     * @throws IllegalStateException token 校验未通过时抛出
     */
    public PixivAccountView verify(long id) {
        accounts.get(id);
        PixivVerifyWorkflow workflow = workflows.newWorkflowStub(PixivVerifyWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        PixivCrawlActivity.VerifyResult result;
        try {
            result = workflow.verify(id);
        } catch (RuntimeException error) {
            Throwable cause = error;
            while (cause != null) {
                if (cause instanceof ApplicationFailure failure) {
                    if ("TokenExpiredException".equals(failure.getType())) accounts.expired(id);
                    else if ("RateLimitException".equals(failure.getType())) accounts.rateLimited(id);
                    break;
                }
                cause = cause.getCause();
            }
            throw error;
        }
        if (result == null || !result.valid()) throw new IllegalStateException("Pixiv token 校验失败");
        accounts.verified(id, result.userId(), result.userName());
        return PixivAccountView.of(accounts.get(id));
    }
}
