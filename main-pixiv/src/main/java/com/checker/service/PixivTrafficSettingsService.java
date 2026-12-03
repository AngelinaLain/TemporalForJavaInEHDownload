package com.checker.service;

import com.checker.model.dto.PixivTrafficSettings;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import java.util.Map;

@Service
public class PixivTrafficSettingsService {
    private static final String KEY = "pixiv:traffic:settings:v1";
    private final StringRedisTemplate redis;

    public PixivTrafficSettingsService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public PixivTrafficSettings get() {
        Map<Object, Object> values = redis.opsForHash().entries(KEY);
        return new PixivTrafficSettings(
                parse(values.get("requests_per_minute"), 12, 600),
                parse(values.get("max_concurrent"), 1, 8));
    }

    public PixivTrafficSettings update(PixivTrafficSettings settings) {
        redis.opsForHash().putAll(KEY, Map.of(
                "requests_per_minute", Integer.toString(settings.requestsPerMinute()),
                "max_concurrent", Integer.toString(settings.maxConcurrent())));
        return settings;
    }

    private int parse(Object value, int fallback, int maximum) {
        if (value == null) return fallback;
        try {
            int parsed = Integer.parseInt(value.toString());
            return parsed >= 1 && parsed <= maximum ? parsed : fallback;
        }
        catch (NumberFormatException invalid) { return fallback; }
    }
}
