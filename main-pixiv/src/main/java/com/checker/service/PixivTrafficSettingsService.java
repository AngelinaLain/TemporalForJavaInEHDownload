package com.checker.service;

import com.checker.model.dto.PixivTrafficSettings;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import java.util.Map;

/**
 * Pixiv 流量参数配置服务，配置存放于 Redis。
 */
@Service
public class PixivTrafficSettingsService {
    private static final String KEY = "pixiv:traffic:settings:v1";
    private final StringRedisTemplate redis;

    /**
     * 构造流量参数配置服务。
     *
     * @param redis Redis 访问模板
     */
    public PixivTrafficSettingsService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 读取当前的流量参数，缺失或越界时回落到默认值。
     *
     * @return 流量参数
     */
    public PixivTrafficSettings get() {
        Map<Object, Object> values = redis.opsForHash().entries(KEY);
        return new PixivTrafficSettings(
                parse(values.get("requests_per_minute"), 12, 600),
                parse(values.get("max_concurrent"), 1, 8));
    }

    /**
     * 保存流量参数。
     *
     * @param settings 流量参数
     * @return 保存后的流量参数
     */
    public PixivTrafficSettings update(PixivTrafficSettings settings) {
        redis.opsForHash().putAll(KEY, Map.of(
                "requests_per_minute", Integer.toString(settings.requestsPerMinute()),
                "max_concurrent", Integer.toString(settings.maxConcurrent())));
        return settings;
    }

    /**
     * 将 Redis 中的值解析为整数，非法或越界时返回默认值。
     *
     * @param value    原始值
     * @param fallback 默认值
     * @param maximum  允许的最大值
     * @return 解析后的整数
     */
    private int parse(Object value, int fallback, int maximum) {
        if (value == null) return fallback;
        try {
            int parsed = Integer.parseInt(value.toString());
            return parsed >= 1 && parsed <= maximum ? parsed : fallback;
        }
        catch (NumberFormatException invalid) { return fallback; }
    }
}
