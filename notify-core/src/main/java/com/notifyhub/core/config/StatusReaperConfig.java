package com.notifyhub.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 启用中间态扫尾、消息有效发送期（TTL）与供应商主动反查配置绑定，
 * 并提供独立双线程调度器，隔离本地扫尾与外部 HTTP 对账查单。
 */
@Configuration
@EnableConfigurationProperties(StatusReaperProperties.class)
public class StatusReaperConfig {

    public static final String STATUS_SCHEDULER_BEAN = "statusTaskScheduler";

    @Bean(name = STATUS_SCHEDULER_BEAN)
    public ThreadPoolTaskScheduler statusTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("notify-status-reaper-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
