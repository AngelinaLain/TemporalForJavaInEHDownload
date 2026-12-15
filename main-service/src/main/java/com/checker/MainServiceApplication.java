package com.checker;

import com.checker.service.network.EhTrafficSettingsService;
import org.springframework.context.annotation.Import;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启动主服务，提供管理接口、下载与入库编排，并启用后台任务和定时调度。
 */
@SpringBootApplication
@EnableAsync
@EnableScheduling
@Import(EhTrafficSettingsService.class)
public class MainServiceApplication {

    /**
     * 应用程序主入口，启动前清除 JDK 对 HTTPS 隧道代理认证的限制
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        // Java 8u111+ 默认禁用了 HTTPS CONNECT 隧道的 Basic 代理认证
        // 必须在 Spring 启动之前清除这个限制，否则带认证的 HTTP 代理无法穿透 HTTPS
        System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "");
        System.setProperty("jdk.http.auth.proxying.disabledSchemes", "");
        SpringApplication.run(MainServiceApplication.class, args);
    }
}
