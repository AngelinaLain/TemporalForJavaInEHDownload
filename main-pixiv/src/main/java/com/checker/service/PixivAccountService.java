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

@Service
public class PixivAccountService {
    private final PixivAccountManager accounts;
    private final PixivOAuthManager oauth;
    private final WorkflowClient workflows;
    public PixivAccountService(PixivAccountManager accounts, PixivOAuthManager oauth, WorkflowClient workflows) {
        this.accounts = accounts; this.oauth = oauth; this.workflows = workflows;
    }
    public List<PixivAccountView> list() { return accounts.list().stream().map(PixivAccountView::of).toList(); }
    public PixivAccountView create(PixivAccountRequest request) {
        return PixivAccountView.of(accounts.save(null, request.accountName(), request.refreshToken(),
                request.priority() == null ? 10 : request.priority(), request.enabled() == null || request.enabled()));
    }
    public PixivAccountView update(long id, PixivAccountRequest request) {
        return PixivAccountView.of(accounts.save(id, request.accountName(), request.refreshToken(),
                request.priority() == null ? 10 : request.priority(), request.enabled() == null || request.enabled()));
    }
    public void delete(long id) { accounts.delete(id); }
    public PixivOAuthStartView startOAuth(PixivOAuthStartRequest request) {
        if (request.accountId() != null) accounts.get(request.accountId());
        return oauth.start(request);
    }
    public PixivAccountView completeOAuth(PixivOAuthCompleteRequest request) {
        PixivOAuthManager.AuthorizedAccount authorization = oauth.complete(request.state(), request.authorizationCode());
        var account = accounts.save(authorization.accountId(), authorization.accountName(),
                authorization.refreshToken(), authorization.priority(), authorization.enabled());
        accounts.verified(account.getId(), authorization.userId(), authorization.userName());
        return PixivAccountView.of(accounts.get(account.getId()));
    }
    public PixivAccountView verify(long id) {
        String token = accounts.token(id);
        PixivVerifyWorkflow workflow = workflows.newWorkflowStub(PixivVerifyWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        PixivCrawlActivity.VerifyResult result;
        try {
            result = workflow.verify(token);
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
        if (result == null || !result.valid()) throw new IllegalStateException("Pixiv token verification failed");
        accounts.verified(id, result.userId(), result.userName());
        return PixivAccountView.of(accounts.get(id));
    }
}
