package com.checker.service.network;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EhTrafficSettingsServiceTest {
    @Test
    void appliesSharedProxyAndOnlyRebuildsClientWhenSettingsChange() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        AiProviderSecretCipher cipher = mock(AiProviderSecretCipher.class);
        EhNetworkClient client = mock(EhNetworkClient.class);
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries("pixiv:proxy:settings:v1")).thenReturn(Map.of(
                "url", "http://127.0.0.1:7893", "username", "clash", "password_ciphertext", "cipher"));
        when(cipher.decrypt("cipher")).thenReturn("secret");
        Map<Object, Object> initialRate = Map.of("enabled", "true", "limit_for_period", "30",
                "refresh_period_seconds", "60", "timeout_seconds", "120", "proxy_cooldown_seconds", "300");
        Map<Object, Object> updatedRate = Map.of("enabled", "true", "limit_for_period", "45",
                "refresh_period_seconds", "60", "timeout_seconds", "120", "proxy_cooldown_seconds", "300");
        when(hashes.entries("eh:traffic:settings:v1")).thenReturn(initialRate, initialRate, updatedRate);

        EhTrafficSettingsService service = new EhTrafficSettingsService(redis, cipher, new EhNetworkConfig(),
                client, "", "", "", "", "");
        service.refresh();
        service.refresh();
        verify(client, times(1)).applyRuntimeSettings(anyList(), any());
        service.refresh();
        verify(client, times(2)).applyRuntimeSettings(anyList(), any());

        org.mockito.ArgumentCaptor<List<EhNetworkConfig.Proxy>> proxies = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.ArgumentCaptor<EhNetworkConfig.RateLimit> rates = org.mockito.ArgumentCaptor.forClass(EhNetworkConfig.RateLimit.class);
        verify(client, times(2)).applyRuntimeSettings(proxies.capture(), rates.capture());
        assertEquals("127.0.0.1", proxies.getAllValues().get(0).get(0).getHost());
        assertEquals("secret", proxies.getAllValues().get(0).get(0).getPassword());
        assertEquals(30, rates.getAllValues().get(0).getLimitForPeriod());
        assertEquals(45, rates.getAllValues().get(1).getLimitForPeriod());
    }
}
