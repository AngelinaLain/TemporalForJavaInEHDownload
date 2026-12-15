package com.checker;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import com.checker.manager.source.EhAccountPoolRefresh;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.checker.service.network.EhTrafficSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkerNetworkSettingsTest {
    @Test void workerRefreshesBothProxyAndRateAndKeepsLastGoodOnRedisFailure() throws Exception {
        assertTrue(List.of(ScraperWorkerApplication.class.getAnnotation(Import.class).value())
                .contains(EhTrafficSettingsService.class));
        assertEquals(2000, EhTrafficSettingsService.class.getMethod("refresh")
                .getAnnotation(Scheduled.class).fixedDelay());
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries("pixiv:proxy:settings:v1")).thenReturn(Map.of("url", "http://localhost:8080"))
                .thenThrow(new IllegalStateException("offline"));
        when(hashes.entries("eh:traffic:settings:v1")).thenReturn(Map.of("limit_for_period", "12"));
        var client = mock(EhNetworkClient.class);
        var service = new EhTrafficSettingsService(redis, mock(AiProviderSecretCipher.class),
                new EhNetworkConfig(), client, "", "", "", "", "");
        service.refresh();
        service.refresh();
        verify(client).applyRuntimeSettings(argThat(p -> p.size() == 1 && p.get(0).getPort() == 8080),
                argThat(rate -> rate.getLimitForPeriod() == 12));
        verifyNoMoreInteractions(client);
    }

    @Test void legacyPlaceholderDoesNotBlockOtherSavedAccounts() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.hasKey("eh:accounts:configured:v1")).thenReturn(true);
        var cipher = new AiProviderSecretCipher("test-only-key-for-migration");
        var json = new ObjectMapper();
        var invalid = cipher.encrypt("ipb_member_id=${EH_MEMBER_ID}; ipb_pass_hash=${EH_PASS_HASH};");
        var valid = cipher.encrypt("ipb_member_id=42; ipb_pass_hash=test; sk=${EH_SK};");
        when(hashes.values("eh:accounts:v1")).thenReturn(List.of(
                json.writeValueAsString(Map.of("enabled", true, "cookieCiphertext", invalid)),
                json.writeValueAsString(Map.of("enabled", true, "cookieCiphertext", valid))));
        var client = mock(EhNetworkClient.class);
        new EhAccountPoolRefresh(redis, json, cipher, client).refresh();
        verify(client).applyCookieAccounts(argThat(pool -> pool.size() == 1
                && "ipb_member_id=42; ipb_pass_hash=test;".equals(pool.get(0).getFullCookieString())));
    }

    @Test void workerBindsSharedHostAndDoesNotInventLegacyCredentials() throws Exception {
        var env = new MockEnvironment().withProperty("REDIS_HOST", "shared-host");
        new YamlPropertySourceLoader().load("worker", new ClassPathResource("application.yaml"))
                .forEach(s -> env.getPropertySources().addLast(s));
        assertEquals("shared-host", env.getProperty("spring.data.redis.host"));
        env.setProperty("EH_REDIS_HOST", "override");
        assertEquals("override", env.getProperty("spring.data.redis.host"));
        var config = Binder.get(env).bind("eh-config", EhNetworkConfig.class).get();
        assertFalse(config.getCookies().isConfigured());
        assertFalse(config.getProxy().isConfigured());
        env.setProperty("EH_MEMBER_ID", "42");
        env.setProperty("EH_PASS_HASH", "test");
        var cookies = Binder.get(env).bind("eh-config", EhNetworkConfig.class).get().getCookies();
        assertTrue(cookies.isConfigured());
        assertEquals("ipb_member_id=42; ipb_pass_hash=test;", cookies.getFullCookieString());
        cookies.setMemberId("${EH_MEMBER_ID}");
        assertFalse(cookies.isConfigured());
    }
}
