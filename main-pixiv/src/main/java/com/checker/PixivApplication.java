package com.checker;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("com.checker.dao")
public class PixivApplication {
    public static void main(String[] args) {
        SpringApplication.run(PixivApplication.class, args);
    }
}
