package com.checker.manager.source;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Apply the frontend-managed EH cookies in the process that actually scrapes galleries. */
@Slf4j
@Component
public class EhAccountPoolRefresh {
    private static final String ACCOUNTS_KEY = "eh:accounts:v1";
    private static final String CONFIGURED_KEY = "eh:accounts:configured:v1";
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final AiProviderSecretCipher cipher;
    private final EhNetworkClient client;
    private List<String> applied;
    private boolean readFailure;

    public EhAccountPoolRefresh(StringRedisTemplate redis, ObjectMapper mapper,
                                AiProviderSecretCipher cipher, EhNetworkClient client) {
        this.redis = redis;
        this.mapper = mapper;
        this.cipher = cipher;
        this.client = client;
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 1000)
    public synchronized void refresh() {
        try {
            if (!Boolean.TRUE.equals(redis.hasKey(CONFIGURED_KEY))) return;
            List<String> current = redis.opsForHash().values(ACCOUNTS_KEY).stream()
                    .map(Object::toString).sorted().toList();
            if (!current.equals(applied)) {
                List<RankedCookie> ranked = new ArrayList<>();
                for (String json : current) {
                    JsonNode account = mapper.readTree(json);
                    if (!account.path("enabled").asBoolean(false)) continue;
                    ranked.add(new RankedCookie(account.path("priority").asInt(),
                            parseCookies(cipher.decrypt(account.path("cookieCiphertext").asText()))));
                }
                ranked.sort(Comparator.comparingInt(RankedCookie::priority).reversed());
                client.applyCookieAccounts(ranked.stream().map(RankedCookie::cookies).toList());
                applied = current;
            }
            readFailure = false;
        } catch (Exception failure) {
            if (!readFailure) log.warn("EH 账号池暂时无法刷新：{}", failure.getClass().getSimpleName());
            readFailure = true;
        }
    }

    private static EhNetworkConfig.Cookies parseCookies(String header) {
        EhNetworkConfig.Cookies cookies = new EhNetworkConfig.Cookies();
        for (String entry : header.split(";")) {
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

    private record RankedCookie(int priority, EhNetworkConfig.Cookies cookies) { }
}
