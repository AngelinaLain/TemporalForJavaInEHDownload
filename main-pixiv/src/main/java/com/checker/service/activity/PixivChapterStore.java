package com.checker.service.activity;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Novel;
import com.checker.manager.account.PixivTokenCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.activity.ActivityInfo;
import io.temporal.client.WorkflowClient;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

@Component
public class PixivChapterStore {
    private final StringRedisTemplate redis;
    private final PixivTokenCipher cipher;
    private final ObjectMapper json;
    private final WorkflowClient client;

    public PixivChapterStore(StringRedisTemplate redis, PixivTokenCipher cipher, ObjectMapper json,
                             @Lazy WorkflowClient client) {
        this.redis = redis;
        this.cipher = cipher;
        this.json = json;
        this.client = client;
    }

    private String key(String runId, long id) {
        return "pixiv:stage:v1:" + runId + ":" + id;
    }

    public Novel read(String runId, long id) {
        String key = key(runId, id);
        byte[] data = redis.execute((RedisCallback<byte[]>) connection ->
                connection.stringCommands().get(key.getBytes(StandardCharsets.UTF_8)));
        try {
            return json.readValue(cipher.decryptChapter(data, key), Novel.class);
        } catch (IOException e) {
            // Keep Jackson source snippets out of workflow failure payloads.
            throw new IllegalStateException("系列暂存章节格式异常");
        }
    }

    public void discard(String runId, List<PixivSeriesActivity.Ref> chapters) {
        redis.delete(chapters.stream().map(ref -> key(runId, ref.novelId())).toList());
    }

    /** Legacy runs already saved each chapter. Only read this activity's own run, using its codec. */
    public LongFunction<Novel> legacy(ActivityInfo info) {
        Map<Long, Novel> saved = new HashMap<>();
        var converter = client.getOptions().getDataConverter();
        try (var history = client.streamHistory(info.getWorkflowId(), info.getRunId())) {
            history.filter(e -> e.hasActivityTaskScheduledEventAttributes())
                    .map(e -> e.getActivityTaskScheduledEventAttributes())
                    .filter(a -> "SaveNovel".equals(a.getActivityType().getName()))
                    .forEach(a -> {
                        Novel novel = converter.fromPayload(a.getInput().getPayloads(0), Novel.class, Novel.class);
                        saved.put(novel.novelId(), novel);
                    });
        }
        return saved::get;
    }
}
