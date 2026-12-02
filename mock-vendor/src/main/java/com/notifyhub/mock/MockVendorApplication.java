package com.notifyhub.mock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 模拟外部供应商服务启动类。
 */
@SpringBootApplication
public class MockVendorApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockVendorApplication.class, args);
    }
}
