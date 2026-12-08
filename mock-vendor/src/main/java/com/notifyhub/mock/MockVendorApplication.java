package com.notifyhub.mock;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 模拟外部供应商服务启动类。
 */
@SpringBootApplication
@EnableScheduling
@MapperScan("com.notifyhub.mock.mapper")
public class MockVendorApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockVendorApplication.class, args);
    }
}
