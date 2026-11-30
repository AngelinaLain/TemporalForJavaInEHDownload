package com.checker.manager.account;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.checker.dao.PixivAccountMapper;
import com.checker.model.dataobject.PixivAccount;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;

/** Credential persistence and atomic least-recently-used selection. */
@Component
public class PixivAccountManager {
    private final PixivAccountMapper mapper;
    private final PixivTokenCipher cipher;

    public PixivAccountManager(PixivAccountMapper mapper, PixivTokenCipher cipher) {
        this.mapper = mapper;
        this.cipher = cipher;
    }

    public List<PixivAccount> list() {
        return mapper.selectList(new LambdaQueryWrapper<PixivAccount>().orderByAsc(PixivAccount::getPriority)
                .orderByAsc(PixivAccount::getId));
    }

    public PixivAccount get(long id) {
        PixivAccount account = mapper.selectById(id);
        if (account == null) throw new IllegalArgumentException("Pixiv account not found");
        return account;
    }

    @Transactional
    public PixivAccount save(Long id, String name, String token, int priority, boolean enabled) {
        if (name == null || name.isBlank() || name.length() > 128) throw new IllegalArgumentException("Invalid account name");
        if (priority < 0 || priority > 1000) throw new IllegalArgumentException("Invalid priority");
        PixivAccount account = id == null ? new PixivAccount() : get(id);
        account.setAccountName(name.trim());
        account.setPriority(priority);
        boolean newToken = token != null && !token.isBlank();
        if (newToken) account.setEncryptedRefreshToken(cipher.encrypt(token.trim()));
        // Editing the label or priority must not revive a known expired credential.
        if (!enabled) account.setStatus("DISABLED");
        else if (newToken || id == null || "DISABLED".equals(account.getStatus())) account.setStatus("ACTIVE");
        if (newToken) account.setCooldownUntil(null);
        if (account.getEncryptedRefreshToken() == null) throw new IllegalArgumentException("refresh token is required");
        if (id == null) mapper.insert(account); else mapper.updateById(account);
        return account;
    }

    @Transactional
    public Selection select() {
        PixivAccount account = mapper.lockNextAvailable();
        if (account == null) throw new NoAvailablePixivAccountException();
        mapper.recordSelection(account.getId());
        return new Selection(account.getId(), cipher.decrypt(account.getEncryptedRefreshToken()));
    }

    public String token(long id) { return cipher.decrypt(get(id).getEncryptedRefreshToken()); }

    public void verified(long id, String userId, String userName) {
        PixivAccount account = get(id);
        account.setPixivUserId(userId);
        account.setPixivUserName(userName);
        if (!"DISABLED".equals(account.getStatus())) account.setStatus("ACTIVE");
        account.setLastError(null);
        account.setCooldownUntil(null);
        mapper.updateById(account);
    }

    public void rateLimited(long id) {
        mapper.rateLimit(id, LocalDateTime.now().plusMinutes(30), "HTTP 429 rate limited");
    }

    public void expired(long id) { mapper.expire(id, "Pixiv refresh token expired"); }
    public void delete(long id) { if (mapper.deleteById(id) == 0) throw new IllegalArgumentException("Pixiv account not found"); }

    public record Selection(long accountId, String refreshToken) { }
    public static final class NoAvailablePixivAccountException extends IllegalStateException {
        public NoAvailablePixivAccountException() { super("No available Pixiv accounts"); }
    }
}
