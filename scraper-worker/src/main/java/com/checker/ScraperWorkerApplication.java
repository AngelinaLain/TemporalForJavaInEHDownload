package com.checker;

import com.checker.service.network.EhTrafficSettingsService;
import org.springframework.context.annotation.Import;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启动抓取工作进程，从任务队列接收画廊检索、元数据读取和下载地址提取任务。
 */
@SpringBootApplication
@EnableScheduling
@Import(EhTrafficSettingsService.class)
public class ScraperWorkerApplication {

    /** 启动应用并注册抓取任务的处理方法。 */
    public static void main(String[] args) {
        SpringApplication.run(ScraperWorkerApplication.class, args);
    }

}
