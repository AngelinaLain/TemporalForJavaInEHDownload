package com.checker.service;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PixivProxyClientFactoryTest {
    @Test
    void usesTheLatestSavedProxyForEachNewRequest() {
        PixivProxySettingsService settings = mock(PixivProxySettingsService.class);
        when(settings.current()).thenReturn(
                new PixivProxySettingsService.ProxySettings("http://10.10.10.32:7893", "reader", "secret"),
                new PixivProxySettingsService.ProxySettings("http://10.10.10.33:7893", "reader", "secret"));
        PixivProxyClientFactory factory = new PixivProxyClientFactory(settings);

        assertEquals("10.10.10.32", ((InetSocketAddress) factory.create(Duration.ofSeconds(30))
                .proxy().address()).getHostString());
        assertEquals("10.10.10.33", ((InetSocketAddress) factory.create(Duration.ofSeconds(30))
                .proxy().address()).getHostString());
    }
}
