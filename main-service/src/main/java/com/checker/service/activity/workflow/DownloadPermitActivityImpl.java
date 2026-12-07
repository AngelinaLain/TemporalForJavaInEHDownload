package com.checker.service.activity.workflow;
import com.checker.manager.workflow.DownloadPermitService;
import com.checker.shared.Constants;
import io.temporal.activity.Activity;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;
/**
 * 下载许可活动的实现，把申请与释放操作连同当前工作流标识一起交给许可服务。
 */
@Component
@ActivityImpl(taskQueues=Constants.TASK_QUEUE)
public class DownloadPermitActivityImpl implements DownloadPermitActivity {
    private final DownloadPermitService permits;
    /**
     * 创建活动实例。
     *
     * @param permits 下载许可服务
     */
    public DownloadPermitActivityImpl(DownloadPermitService permits) { this.permits=permits; }
    /**
     * 申请指定画廊的下载许可，必要时排队等待。
     *
     * @param gid 画廊 GID
     * @return 持有许可的工作流标识
     */
    public String acquireDownloadPermit(Long gid) {
        var info=Activity.getExecutionContext().getInfo();
        return permits.acquire(gid,info.getWorkflowId(),info.getRunId());
    }
    /**
     * 释放指定画廊的下载许可，唤醒排队中的下一个任务。
     *
     * @param gid 画廊 GID
     */
    public void releaseDownloadPermit(Long gid) {
        var info=Activity.getExecutionContext().getInfo();
        permits.release(gid,info.getWorkflowId(),info.getRunId());
    }
}
