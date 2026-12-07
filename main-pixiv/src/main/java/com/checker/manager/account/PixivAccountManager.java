package com.checker.manager.account;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.checker.dao.PixivAccountMapper;
import com.checker.model.dataobject.PixivAccount;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Pixiv 账号凭证管理，负责账号的增删改查与“最近最少使用”的原子选取。
 *
 * <p>refresh token 一律经 {@link PixivTokenCipher} 加密后落库，明文不持久化。</p>
 */
@Component
public class PixivAccountManager {
    /** 账号数据访问对象。 */
    private final PixivAccountMapper mapper;
    /** refresh token 加解密器。 */
    private final PixivTokenCipher cipher;

    /**
     * 构造账号管理器。
     *
     * @param mapper 账号数据访问对象
     * @param cipher refresh token 加解密器
     */
    public PixivAccountManager(PixivAccountMapper mapper, PixivTokenCipher cipher) {
        this.mapper = mapper;
        this.cipher = cipher;
    }

    /**
     * 按优先级升序查询全部账号，同优先级按 ID 升序。
     *
     * @return 账号列表，可能为空
     */
    public List<PixivAccount> list() {
        return mapper.selectList(new LambdaQueryWrapper<PixivAccount>().orderByAsc(PixivAccount::getPriority)
                .orderByAsc(PixivAccount::getId));
    }

    /**
     * 按主键查询账号。
     *
     * @param id 账号 ID
     * @return 账号实体
     * @throws IllegalArgumentException 账号不存在时抛出
     */
    public PixivAccount get(long id) {
        PixivAccount account = mapper.selectById(id);
        if (account == null) throw new IllegalArgumentException("Pixiv 账号不存在");
        return account;
    }

    /**
     * 新建或更新账号；仅在传入新 token 时才覆盖已存凭证。
     *
     * @param id       账号 ID，为 {@code null} 表示新建
     * @param name     账号名称，长度不超过 128
     * @param token    refresh token 明文，为空表示沿用旧值
     * @param priority 选取优先级，取值 0-1000，数值越小越先被选中
     * @param enabled  是否启用，为 {@code false} 时状态置为 DISABLED
     * @return 保存后的账号实体
     * @throws IllegalArgumentException 名称、优先级非法或缺少 refresh token 时抛出
     */
    @Transactional
    public PixivAccount save(Long id, String name, String token, int priority, boolean enabled) {
        if (name == null || name.isBlank() || name.length() > 128) throw new IllegalArgumentException("账号名称非法");
        if (priority < 0 || priority > 1000) throw new IllegalArgumentException("优先级非法");
        PixivAccount account = id == null ? new PixivAccount() : get(id);
        account.setAccountName(name.trim());
        account.setPriority(priority);
        boolean newToken = token != null && !token.isBlank();
        if (newToken) account.setEncryptedRefreshToken(cipher.encrypt(token.trim()));
        // Editing the label or priority must not revive a known expired credential.
        if (!enabled) account.setStatus("DISABLED");
        else if (newToken || id == null || "DISABLED".equals(account.getStatus())) account.setStatus("ACTIVE");
        if (newToken) account.setCooldownUntil(null);
        if (account.getEncryptedRefreshToken() == null) throw new IllegalArgumentException("refresh token 不能为空");
        if (id == null) mapper.insert(account); else mapper.updateById(account);
        return account;
    }

    /**
     * 原子选取一个可用账号，并记录本次使用时间。
     *
     * @return 选中的账号 ID 与解密后的 refresh token
     * @throws NoAvailablePixivAccountException 没有可用账号时抛出
     */
    @Transactional
    public Selection select() {
        PixivAccount account = mapper.lockNextAvailable();
        if (account == null) throw new NoAvailablePixivAccountException();
        mapper.recordSelection(account.getId());
        return new Selection(account.getId(), cipher.decrypt(account.getEncryptedRefreshToken()));
    }

    /**
     * 获取指定账号解密后的 refresh token。
     *
     * @param id 账号 ID
     * @return refresh token 明文
     */
    public String token(long id) { return cipher.decrypt(get(id).getEncryptedRefreshToken()); }

    /**
     * 标记账号验证通过，回填 Pixiv 用户信息并清除错误与冷却状态。
     *
     * @param id       账号 ID
     * @param userId   Pixiv 用户 ID
     * @param userName Pixiv 用户名
     */
    public void verified(long id, String userId, String userName) {
        PixivAccount account = get(id);
        account.setPixivUserId(userId);
        account.setPixivUserName(userName);
        if (!"DISABLED".equals(account.getStatus())) account.setStatus("ACTIVE");
        account.setLastError(null);
        account.setCooldownUntil(null);
        mapper.updateById(account);
    }

    /**
     * 标记账号被限流，冷却 30 分钟。
     *
     * @param id 账号 ID
     */
    public void rateLimited(long id) {
        mapper.rateLimit(id, LocalDateTime.now().plusMinutes(30), "HTTP 429 rate limited");
    }

    /**
     * 标记账号的 refresh token 已失效。
     *
     * @param id 账号 ID
     */
    public void expired(long id) { mapper.expire(id, "Pixiv refresh token expired"); }

    /**
     * 删除账号。
     *
     * @param id 账号 ID
     * @throws IllegalArgumentException 账号不存在时抛出
     */
    public void delete(long id) { if (mapper.deleteById(id) == 0) throw new IllegalArgumentException("Pixiv 账号不存在"); }

    /**
     * 一次账号选取结果。
     *
     * @param accountId    账号 ID
     * @param refreshToken 解密后的 refresh token
     */
    public record Selection(long accountId, String refreshToken) { }
    /** 没有可用的 Pixiv 账号时抛出的异常。 */
    public static final class NoAvailablePixivAccountException extends IllegalStateException {
        /** 以默认中文消息构造异常。 */
        public NoAvailablePixivAccountException() { super("没有可用的 Pixiv 账号"); }
    }
}
