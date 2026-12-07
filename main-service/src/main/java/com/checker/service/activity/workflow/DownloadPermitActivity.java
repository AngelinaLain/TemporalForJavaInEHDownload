package com.checker.service.activity.workflow;
import io.temporal.activity.ActivityInterface;
/**
 * 下载许可活动接口，用于在跨工作流的下载任务之间做并发限流。
 */
@ActivityInterface
public interface DownloadPermitActivity {
    /**
     * 申请指定画廊的下载许可，必要时排队等待。
     *
     * @param gid 画廊 GID
     * @return 持有许可的工作流标识
     */
    String acquireDownloadPermit(Long gid);
    /**
     * 释放指定画廊的下载许可，唤醒排队中的下一个任务。
     *
     * @param gid 画廊 GID
     */
    void releaseDownloadPermit(Long gid);
}
