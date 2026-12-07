package com.checker.service.workflow.rss;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
/**
 * RSS 定时调度工作流：每次触发选择一个到期订阅并启动其轮询。
 */
@WorkflowInterface
public interface RssTickWorkflow { @WorkflowMethod void tick(); }
