package com.checker.service;

import com.checker.manager.account.PixivTokenCipher;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PixivProxySettingsServiceTest {
    @Test
    void savesEncryptedPasswordAndKeepsItWhenTheFormLeavesItBlank() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        Map<Object, Object> stored = new HashMap<>();
        when(redis.opsForHash()).thenReturn(hash);
        when(hash.entries(PixivProxySettingsService.KEY)).thenAnswer(call -> new HashMap<>(stored));
        when(redis.hasKey(PixivProxySettingsService.KEY)).thenAnswer(call -> !stored.isEmpty());
        doAnswer(call -> { stored.putAll(call.getArgument(1)); return null; })
                .when(hash).putAll(eq(PixivProxySettingsService.KEY), anyMap());
        var service = new PixivProxySettingsService(redis, new PixivTokenCipher("test-master-key-long-enough"),
                "", "", "");

        var saved = service.update(new PixivProxySettingsService.ProxyUpdate(
                "http://10.10.10.32:7893", "reader", "example-secret", false));
        assertTrue(saved.passwordConfigured());
        assertNotEquals("example-secret", stored.get("password_ciphertext"));
        assertEquals("example-secret", service.current().password());
        assertEquals("SAVED", service.get().source());

        service.update(new PixivProxySettingsService.ProxyUpdate(
                "http://10.10.10.32:7893", "reader", null, false));
        assertEquals("example-secret", service.current().password());
        service.update(new PixivProxySettingsService.ProxyUpdate(
                "http://10.10.10.32:7893", "reader", null, true));
        assertEquals("", service.current().password());
    }

    @Test
    void rejectsCredentialsEmbeddedInProxyUrl() {
        assertThrows(IllegalArgumentException.class, () ->
                PixivProxySettingsService.validateUrl("http://reader:secret@10.10.10.32:7893"));
    }

    @Test
    void hidesCredentialsFromLegacyEnvironmentUrl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hash);
        when(hash.entries(PixivProxySettingsService.KEY)).thenReturn(Map.of());
        var service = new PixivProxySettingsService(redis, new PixivTokenCipher("test-master-key-long-enough"),
                "http://reader:example-secret@10.10.10.32:7893", "", "");

        assertEquals("http://10.10.10.32:7893", service.get().url());
        assertEquals("reader", service.get().username());
        assertTrue(service.get().passwordConfigured());
    }
}
