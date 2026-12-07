package com.checker.service.workflow.rss;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
/**
 * RSS 订阅轮询工作流：按订阅 ID 与本轮修订号执行一次抓取与派发。
 */
@WorkflowInterface
public interface RssPollWorkflow { @WorkflowMethod void poll(String id,int revision); }
