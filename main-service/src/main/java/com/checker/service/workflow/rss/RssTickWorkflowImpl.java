package com.checker.service.workflow.rss;
import com.checker.service.activity.rss.RssActivities;
import com.checker.shared.Constants;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;
/**
 * RSS 定时调度工作流实现：调用运行时活动选择一个到期订阅并启动轮询。
 */
@WorkflowImpl(taskQueues=Constants.TASK_QUEUE)
public class RssTickWorkflowImpl implements RssTickWorkflow {
    /**
     * 执行一次调度：挑选一个到期订阅并启动其轮询工作流。
     */
    public void tick() {
        Workflow.newActivityStub(RssActivities.class,ActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofMinutes(5)).setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build()).rssTick();
    }
}
