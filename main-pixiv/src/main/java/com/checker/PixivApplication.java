package com.checker;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.checker.dao")
@EnableScheduling
public class PixivApplication {
    public static void main(String[] args) {
        SpringApplication.run(PixivApplication.class, args);
    }
}
