package com.checker.service.network;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EhAccountServiceTest {
    @Test
    void migratesLegacyCookieAndNeverPersistsLoginPassword() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        EhNetworkClient client = mock(EhNetworkClient.class);
        Map<Object, Object> saved = new HashMap<>();
        AtomicBoolean configured = new AtomicBoolean();
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.hasKey("eh:accounts:configured:v1")).thenAnswer(call -> configured.get());
        when(hashes.values("eh:accounts:v1")).thenAnswer(call -> new ArrayList<>(saved.values()));
        when(hashes.get(eq("eh:accounts:v1"), any())).thenAnswer(call -> saved.get(call.getArgument(1)));
        doAnswer(call -> { saved.put(call.getArgument(1), call.getArgument(2)); return null; })
                .when(hashes).put(eq("eh:accounts:v1"), any(), any());
        doAnswer(call -> { configured.set(true); return null; })
                .when(values).set(eq("eh:accounts:configured:v1"), eq("true"));

        EhNetworkConfig config = new EhNetworkConfig();
        config.getCookies().setMemberId("legacy-id");
        config.getCookies().setPassHash("legacy-hash");
        AiProviderSecretCipher cipher = new AiProviderSecretCipher("test-master-key-with-enough-entropy");
        EhAccountService service = new EhAccountService(redis, new ObjectMapper(), cipher, client, config);

        assertEquals(1, service.list().size());
        assertFalse(saved.values().iterator().next().toString().contains("legacy-hash"));
        EhNetworkConfig.Cookies newCookies = new EhNetworkConfig.Cookies();
        newCookies.setMemberId("new-id");
        newCookies.setPassHash("new-hash");
        when(client.login("alice", "secret-password")).thenReturn(newCookies);
        var added = service.login(new EhAccountService.LoginRequest(null, "Alice", "alice", "secret-password", 10, true));
        assertEquals("alice", added.username());
        assertEquals(2, service.list().size());
        assertTrue(saved.values().stream().noneMatch(value -> value.toString().contains("secret-password")
                || value.toString().contains("new-hash")));
        verify(client, atLeastOnce()).applyCookieAccounts(anyList());
    }
}
