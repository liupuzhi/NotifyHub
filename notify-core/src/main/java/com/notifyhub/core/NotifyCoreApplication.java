package com.notifyhub.core;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * NotifyHub 中台主服务启动类。
 */
@SpringBootApplication
@MapperScan("com.notifyhub.core.mapper")
public class NotifyCoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotifyCoreApplication.class, args);
    }
}
