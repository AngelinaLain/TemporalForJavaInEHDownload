package com.checker.temporal.activity;

import com.checker.dto.GallerySourceRequest;
import com.checker.dto.GallerySourceResult;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

import java.io.IOException;

/**
 * 定义抓取节点按画廊链接采集标签与封面指纹的任务。
 */
@ActivityInterface
public interface GallerySourceActivity {
    /**
     * 采集单个画廊的源站数据。
     *
     * @param request 画廊 GID、token 及需要采集的内容类型
     * @return 采集结果，包含标签、封面指纹等字段
     * @throws IOException 访问源站或读取封面时发生 I/O 错误
     */
    @ActivityMethod
    GallerySourceResult collectGallerySource(GallerySourceRequest request) throws IOException;
}
