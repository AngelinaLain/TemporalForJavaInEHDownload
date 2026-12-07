package com.checker;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Pixiv 导入服务启动类。
 */
@SpringBootApplication
@MapperScan("com.checker.dao")
@EnableScheduling
public class PixivApplication {
    /**
     * 启动 Spring Boot 应用。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(PixivApplication.class, args);
    }
}
