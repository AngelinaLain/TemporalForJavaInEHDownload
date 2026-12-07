package com.checker.manager.account;

import com.checker.model.dto.PixivOAuthStartRequest;
import com.checker.service.PixivProxyClientFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PixivOAuthManagerTest {
    @Test
    void parsesOnlyAuthorizationCodeFromCallback() {
        assertEquals("abc12345", PixivOAuthManager.extractCode(
                "pixiv://account/login?state=ignored&code=abc12345&via=login"));
        assertThrows(IllegalArgumentException.class,
                () -> PixivOAuthManager.extractCode("pixiv://account/login?state=ignored"));
    }

    @Test
    void storesOneUsePkceVerifierWithoutCredentials() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        AtomicReference<String> saved = new AtomicReference<>();
        doAnswer(call -> { saved.set(call.getArgument(1)); return null; })
                .when(values).set(startsWith("pixiv:oauth:state:"), anyString(), eq(Duration.ofSeconds(300)));
        var manager = new PixivOAuthManager(redis, new ObjectMapper(), mock(PixivProxyClientFactory.class));
        var result = manager.start(new PixivOAuthStartRequest("Alice", 5, true, null));
        assertTrue(result.loginUrl().startsWith("https://app-api.pixiv.net/web/v1/login?code_challenge="));
        assertFalse(result.loginUrl().contains("Alice"));
        var state = new ObjectMapper().readValue(saved.get(), PixivOAuthManager.AuthorizationState.class);
        assertEquals("Alice", state.accountName());
        assertEquals(43, state.verifier().length());
        assertEquals(300, result.expiresInSeconds());
    }
}
