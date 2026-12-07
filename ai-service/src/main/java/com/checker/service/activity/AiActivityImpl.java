package com.checker.service.activity;

import com.checker.shared.Constants;
import com.checker.service.ai.AiTextService;
import com.checker.temporal.activity.AiActivity;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.ActivityImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * 执行任务队列中的 AI 摘要生成工作。
 * 本类运行在拥有模型配置的 AI 服务中，主服务只负责派发任务；连接失败由任务引擎重试。
 */
@Slf4j
@Component
@ActivityImpl(taskQueues = Constants.AI_TASK_QUEUE)
public class AiActivityImpl implements AiActivity {

    /** AI 节点不可用时使用的失败类型标识。 */
    private static final String GPU_UNAVAILABLE = "AI_NODE_UNAVAILABLE";

    private final AiTextService textService;

    /**
     * 注入 AI 文本服务。
     *
     * @param textService AI 文本服务
     */
    @Autowired
    public AiActivityImpl(AiTextService textService) {
        this.textService = textService;
    }

    /**
     * 整理缺失的标题和标签后请求摘要，将网络故障转换成任务引擎可识别的失败原因。
     *
     * @param title 画廊标题
     * @param tags 画廊标签
     * @return 生成的画廊摘要
     * @throws ApplicationFailure AI 返回空摘要或 GPU 节点不可用时抛出
     */
    @Override
    public String generateGallerySummary(String title, List<String> tags) {
        try {
            String summary = textService.generateGallerySummary(title, tags);
            if (summary == null || summary.isBlank()) {
                throw ApplicationFailure.newFailure("AI 返回的摘要为空", "AI_EMPTY_RESPONSE");
            }
            return summary;
        } catch (RestClientException | org.springframework.web.reactive.function.client.WebClientRequestException |
                 TransientAiException failure) {
            log.warn("GPU 节点不可用；由 eh-ai-service 的 Temporal Worker 重试: {}", failure.getMessage());
            throw ApplicationFailure.newFailure("GPU节点离线或未响应", GPU_UNAVAILABLE);
        }
    }
}
