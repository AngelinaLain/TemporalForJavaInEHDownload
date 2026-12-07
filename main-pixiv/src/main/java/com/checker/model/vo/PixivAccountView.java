package com.checker.model.vo;

import com.checker.model.dataobject.PixivAccount;
import java.time.LocalDateTime;


/**
 * Pixiv 账号视图对象，向前端展示账号状态、配额与冷却信息。
 *
 * <p>该对象不包含加密的 refresh token 等敏感字段。</p>
 *
 * @param id            账号 ID
 * @param accountName   账号备注名称
 * @param pixivUserId   Pixiv 用户 ID
 * @param pixivUserName Pixiv 用户名
 * @param status        账号状态，取值为 ACTIVE 或 DISABLED
 * @param cooldownUntil 冷却结束时间，未处于冷却时为空
 * @param priority      调度优先级，数值越大越优先，默认 10
 * @param totalRequests 累计请求次数
 * @param lastUsedAt    最近一次使用时间
 * @param lastError     最近一次失败的说明
 */
public record PixivAccountView(long id, String accountName, String pixivUserId, String pixivUserName,
                               String status, LocalDateTime cooldownUntil, int priority,
                               long totalRequests, LocalDateTime lastUsedAt, String lastError) {
    /**
     * 把账号实体转换为视图对象，并为可能为空的数值字段补默认值。
     *
     * @param account 账号实体
     * @return Pixiv 账号视图对象
     */
    public static PixivAccountView of(PixivAccount account) {
        return new PixivAccountView(account.getId(), account.getAccountName(), account.getPixivUserId(),
                account.getPixivUserName(), account.getStatus(), account.getCooldownUntil(),
                account.getPriority() == null ? 10 : account.getPriority(),
                account.getTotalRequests() == null ? 0 : account.getTotalRequests(),
                account.getLastUsedAt(), account.getLastError());
    }
}
