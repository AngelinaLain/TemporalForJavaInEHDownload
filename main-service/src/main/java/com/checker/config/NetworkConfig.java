package com.checker.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 创建调用其他内部服务的网络客户端，通过服务名发现地址，并为 AI 内部请求附带访问令牌。
 */
@Configuration
public class NetworkConfig {

    /**
     * 创建支持服务发现的请求客户端；配置了 AI 内部令牌时，统一加入请求头供下游服务验证。
     *
     * @param aiInternalToken 调用 AI 服务时附带的内部访问令牌，为空表示不附加该请求头
     * @return 支持按服务名发起请求的客户端
     */
    @Bean
    @Primary
    @LoadBalanced // 允许使用注册中心里的服务名发起请求，由服务发现机制选择实际地址。
    public RestTemplate loadBalancedRestTemplate(@Value("${ai.internal-token:}") String aiInternalToken) {
        RestTemplate template = new RestTemplate();
        if (aiInternalToken != null && !aiInternalToken.isBlank()) {
            template.getInterceptors().add((request, body, execution) -> {
                request.getHeaders().set("X-AI-Internal-Token", aiInternalToken);
                return execution.execute(request, body);
            });
        }
        return template;
    }

    /** 漫画推理单独使用长超时，避免影响其他内部调用。 */
    @Bean
    @LoadBalanced
    public RestTemplate comicHttp(@Value("${ai.internal-token:}") String token) {
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(720_000);
        var client=new RestTemplate(factory);
        if(token!=null && !token.isBlank()) {
            client.getInterceptors().add((request,body,execution)->{
                request.getHeaders().set("X-AI-Internal-Token",token);
                return execution.execute(request,body);
            });
        }
        return client;
    }
}
