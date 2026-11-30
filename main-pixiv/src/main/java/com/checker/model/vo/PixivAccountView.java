package com.checker.model.vo;

import com.checker.model.dataobject.PixivAccount;
import java.time.LocalDateTime;

/** Never includes encrypted or plaintext refresh tokens. */
public record PixivAccountView(long id, String accountName, String pixivUserId, String pixivUserName,
                               String status, LocalDateTime cooldownUntil, int priority,
                               long totalRequests, LocalDateTime lastUsedAt, String lastError) {
    public static PixivAccountView of(PixivAccount account) {
        return new PixivAccountView(account.getId(), account.getAccountName(), account.getPixivUserId(),
                account.getPixivUserName(), account.getStatus(), account.getCooldownUntil(),
                account.getPriority() == null ? 10 : account.getPriority(),
                account.getTotalRequests() == null ? 0 : account.getTotalRequests(),
                account.getLastUsedAt(), account.getLastError());
    }
}
