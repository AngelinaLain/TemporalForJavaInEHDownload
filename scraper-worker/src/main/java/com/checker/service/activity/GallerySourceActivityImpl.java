package com.checker.service.activity;

import com.checker.dto.GallerySourceRequest;
import com.checker.dto.GallerySourceResult;
import com.checker.manager.source.GallerySourceManager;
import com.checker.shared.Constants;
import com.checker.temporal.activity.GallerySourceActivity;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** 接收源站读取任务，保持跨服务活动契约独立于外部请求实现。 */
@Component
@ActivityImpl(taskQueues = Constants.SCRAPER_TASK_QUEUE)
public class GallerySourceActivityImpl implements GallerySourceActivity {
    private final GallerySourceManager source;

    /**
     * 注入源站读取管理器。
     *
     * @param source 源站读取管理器
     */
    public GallerySourceActivityImpl(GallerySourceManager source) {
        this.source = source;
    }

    /**
     * 读取源站标签或封面指纹，异常交由 Temporal 重试或终止。
     *
     * @param request 源站读取请求
     * @return 标签列表或封面指纹，另一项为空
     * @throws IOException 源站响应格式无效或读取失败时抛出
     */
    @Override
    public GallerySourceResult collectGallerySource(GallerySourceRequest request) throws IOException {
        return source.collectGallerySource(request);
    }
}
