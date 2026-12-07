package com.checker.config.rss;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;

/**
 * 读取 RSS 订阅抓取的开关、RSSHub 地址以及批次调度参数，并校验各项取值区间。
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "rss")
public class RssConfig {
    /** 是否启用 RSS 定时抓取。 */
    private boolean enabled = true;
    /** RSSHub 服务基础地址，抓取时在此地址后拼接订阅路由。 */
    private String hubUrl = "http://rsshub:1200";
    /** 单条订阅的最大重试次数，取值 1-20。 */
    @Min(1) @Max(20) private int maxAttempts = 5;
    /** 单批处理的条目数量，取值 1-25。 */
    @Min(1) @Max(25) private int batchSize = 25;
    /** 允许同时处理的批次数，取值 1-20。 */
    @Min(1) @Max(20) private int maxActiveBatches = 2;
}
