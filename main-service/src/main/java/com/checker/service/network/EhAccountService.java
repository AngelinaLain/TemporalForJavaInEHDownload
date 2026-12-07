package com.checker.service.network;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Encrypted EH gallery cookie pool. Passwords are used once for forum login and never persisted. */
@Slf4j
@Service
public class EhAccountService {
    private static final String ACCOUNTS_KEY = "eh:accounts:v1";
    private static final String CONFIGURED_KEY = "eh:accounts:configured:v1";
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final AiProviderSecretCipher cipher;
    private final EhNetworkClient client;
    private final EhNetworkConfig config;
    private volatile List<Account> applied;
    private boolean readFailure;

    public EhAccountService(StringRedisTemplate redis, ObjectMapper mapper,
                            AiProviderSecretCipher cipher, EhNetworkClient client, EhNetworkConfig config) {
        this.redis = redis;
        this.mapper = mapper;
        this.cipher = cipher;
        this.client = client;
        this.config = config;
    }

    public List<AccountView> list() {
        migrateLegacy();
        return accounts().stream().sorted(Comparator.comparingInt(Account::priority).reversed())
                .map(a -> new AccountView(a.id(), a.name(), a.username(), a.priority(),
                        a.enabled(), a.lastLoginAt())).toList();
    }

    public synchronized AccountView login(LoginRequest request) throws IOException {
        migrateLegacy();
        if (request == null || blank(request.name()) || blank(request.username()) || blank(request.password()))
            throw new IllegalArgumentException("请填写账号名称、EH 用户名和密码");
        if (request.name().length() > 128 || request.username().length() > 128)
            throw new IllegalArgumentException("账号名称或用户名过长");
        String id = request.id() == null || request.id().isBlank() ? UUID.randomUUID().toString() : request.id();
        Account old = request.id() == null ? null : account(id);
        if (request.id() != null && old == null) throw new IllegalArgumentException("EH 账号不存在");
        EhNetworkConfig.Cookies cookies = client.login(request.username(), request.password());
        int priority = request.priority() == null ? (old == null ? 10 : old.priority()) : request.priority();
        validatePriority(priority);
        boolean enabled = request.enabled() == null ? old == null || old.enabled() : request.enabled();
        Account updated = new Account(id, request.name().trim(), request.username().trim(), priority, enabled,
                cipher.encrypt(cookies.getFullCookieString()), Instant.now().toString());
        persist(updated);
        applyLatest();
        return view(updated);
    }

    public synchronized AccountView update(String id, SettingsRequest request) {
        migrateLegacy();
        Account old = require(id);
        if (request == null || blank(request.name()) || request.name().length() > 128)
            throw new IllegalArgumentException("请输入有效的账号名称");
        int priority = request.priority() == null ? old.priority() : request.priority();
        validatePriority(priority);
        Account updated = new Account(id, request.name().trim(), old.username(), priority,
                request.enabled() == null ? old.enabled() : request.enabled(),
                old.cookieCiphertext(), old.lastLoginAt());
        persist(updated);
        applyLatest();
        return view(updated);
    }

    public synchronized void delete(String id) {
        migrateLegacy();
        require(id);
        redis.opsForHash().delete(ACCOUNTS_KEY, id);
        applyLatest();
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 1000)
    public synchronized void refresh() {
        try {
            applyLatest();
            readFailure = false;
        } catch (RuntimeException failure) {
            if (!readFailure) log.warn("EH 账号池暂时无法刷新：{}", failure.getClass().getSimpleName());
            readFailure = true;
        }
    }

    private void applyLatest() {
        migrateLegacy();
        if (!Boolean.TRUE.equals(redis.hasKey(CONFIGURED_KEY))) return;
        List<Account> current = accounts();
        if (!current.equals(applied)) {
            List<EhNetworkConfig.Cookies> cookies = current.stream().filter(Account::enabled)
                    .sorted(Comparator.comparingInt(Account::priority).reversed())
                    .map(a -> parseCookies(cipher.decrypt(a.cookieCiphertext()))).toList();
            client.applyCookieAccounts(cookies);
            applied = current;
        }
    }

    /** Surface existing .env cookie accounts in the UI before switching to the saved pool. */
    private synchronized void migrateLegacy() {
        if (Boolean.TRUE.equals(redis.hasKey(CONFIGURED_KEY))) return;
        List<EhNetworkConfig.Cookies> legacy = config.getCookiePool() == null ? List.of()
                : config.getCookiePool().stream().filter(EhNetworkConfig.Cookies::isConfigured).toList();
        if (legacy.isEmpty() && config.getCookies().isConfigured()) legacy = List.of(config.getCookies());
        int index = 1;
        for (EhNetworkConfig.Cookies cookies : legacy) {
            Account imported = new Account(UUID.randomUUID().toString(), "原有环境变量账号 " + index++,
                    "环境变量导入", 10, true, cipher.encrypt(cookies.getFullCookieString()),
                    Instant.now().toString());
            persist(imported);
        }
    }

    private static EhNetworkConfig.Cookies parseCookies(String cookieHeader) {
        EhNetworkConfig.Cookies cookies = new EhNetworkConfig.Cookies();
        for (String entry : cookieHeader.split(";")) {
            String[] pair = entry.trim().split("=", 2);
            if (pair.length != 2) continue;
            switch (pair[0]) {
                case "ipb_member_id" -> cookies.setMemberId(pair[1]);
                case "ipb_pass_hash" -> cookies.setPassHash(pair[1]);
                case "sk" -> cookies.setSk(pair[1]);
                case "star" -> cookies.setStar(pair[1]);
                default -> { }
            }
        }
        if (!cookies.isConfigured()) throw new IllegalStateException("EH 账号 Cookie 已损坏");
        return cookies;
    }

    private List<Account> accounts() {
        return redis.opsForHash().values(ACCOUNTS_KEY).stream().map(value -> decode(value.toString())).toList();
    }

    private Account account(String id) {
        Object value = redis.opsForHash().get(ACCOUNTS_KEY, id);
        return value == null ? null : decode(value.toString());
    }

    private Account require(String id) {
        Account found = account(id);
        if (found == null) throw new IllegalArgumentException("EH 账号不存在");
        return found;
    }

    private Account decode(String json) {
        try { return mapper.readValue(json, Account.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("EH 账号记录损坏", e); }
    }

    private void persist(Account account) {
        try {
            redis.opsForHash().put(ACCOUNTS_KEY, account.id(), mapper.writeValueAsString(account));
            redis.opsForValue().set(CONFIGURED_KEY, "true");
        } catch (JsonProcessingException e) { throw new IllegalStateException("EH 账号保存失败", e); }
    }

    private static AccountView view(Account a) {
        return new AccountView(a.id(), a.name(), a.username(), a.priority(), a.enabled(), a.lastLoginAt());
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static void validatePriority(int priority) {
        if (priority < 0 || priority > 1000) throw new IllegalArgumentException("账号优先级须在 0 到 1000 之间");
    }

    private record Account(String id, String name, String username, int priority, boolean enabled,
                           String cookieCiphertext, String lastLoginAt) { }
    public record AccountView(String id, String name, String username, int priority, boolean enabled,
                              String lastLoginAt) { }
    public record LoginRequest(String id, String name, String username, String password,
                               Integer priority, Boolean enabled) { }
    public record SettingsRequest(String name, Integer priority, Boolean enabled) { }
}
