package com.checker.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 独立于 OpenAI 供应商，只有 ai-service 持有 Image AI 的凭据。 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ai.image")
public class ImageAiProperties {
    private boolean enabled;
    private String baseUrl = "";
    private String apiKey = "";
    private int timeoutSeconds = 20;
    private boolean clipEnabled = true;
}
