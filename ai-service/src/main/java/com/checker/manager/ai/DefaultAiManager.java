package com.checker.manager.ai;

import org.springframework.ai.chat.ChatClient;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** 封装应用默认模型的供应商调用，业务层不依赖响应对象结构。 */
@Component
public class DefaultAiManager {
    private final ChatClient chatClient;

    /**
     * 注入应用默认的聊天客户端。
     *
     * @param chatClient Spring AI 聊天客户端
     */
    public DefaultAiManager(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    /**
     * 使用默认模型处理结构化提示词，并只返回正文内容。
     *
     * @param prompt 聊天提示词
     * @return 模型返回的正文
     */
    public String call(Prompt prompt) {
        return chatClient.call(prompt).getResult().getOutput().getContent();
    }

    /**
     * 使用默认模型处理纯文本提示词。
     *
     * @param prompt 提示词文本
     * @return 模型返回的正文
     */
    public String call(String prompt) {
        return chatClient.call(prompt);
    }
}
