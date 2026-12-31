package com.checker.service.activity.archive;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import io.temporal.activity.ActivityExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/** 按独立的时间间隔上报活动心跳与下载字节数。 */
@Slf4j
@RequiredArgsConstructor
final class ImportProgress {
    private static final long HEARTBEAT_INTERVAL_MS = 15_000;
    private static final long DATABASE_PROGRESS_INTERVAL_MS = 3_000;
    private final EhGalleriesMapper galleriesMapper;
    private final ActivityExecutionContext ctx;
    private final Long gid;

    /**
     * 进度回调同时承担 Temporal 心跳与可选的数据库进度更新。数据库展示失败不应中断下载，
     * 但 heartbeat 抛出的取消/超时异常必须继续传播，让旧 Activity 尽快停止。
     */
    LongConsumer heartbeatProgress(String phase, boolean updateDatabase) {
        AtomicLong lastHeartbeat = new AtomicLong(0);
        AtomicLong lastDatabaseUpdate = new AtomicLong(0);
        return bytes -> {
            long now = System.currentTimeMillis();
            long previousHeartbeat = lastHeartbeat.get();
            if (now - previousHeartbeat >= HEARTBEAT_INTERVAL_MS
                    && lastHeartbeat.compareAndSet(previousHeartbeat, now)) {
                ctx.heartbeat(phase + ": " + bytes + " bytes, GID: " + gid);
            }
            long previousDatabaseUpdate = lastDatabaseUpdate.get();
            if (updateDatabase && now - previousDatabaseUpdate >= DATABASE_PROGRESS_INTERVAL_MS
                    && lastDatabaseUpdate.compareAndSet(previousDatabaseUpdate, now)) {
                updateDownloadedBytesBestEffort(bytes);
            }
        };
    }

    /** 尽力更新页面展示进度，展示写库失败不影响正在进行的下载。 */
    void updateDownloadedBytesBestEffort(long bytes) {
        try {
            EhGalleriesEntity update = new EhGalleriesEntity();
            update.setGid(gid);
            update.setDownloadedBytes(bytes);
            galleriesMapper.updateById(update);
        } catch (RuntimeException e) {
            log.warn("下载进度写库失败但不影响下载, GID: {}, 原因: {}", gid, e.getMessage());
        }
    }
}
