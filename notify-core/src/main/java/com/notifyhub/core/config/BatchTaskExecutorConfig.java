package com.notifyhub.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 人群包流式群发后台线程池配置。
 */
@Configuration
@EnableConfigurationProperties(BatchTaskProperties.class)
public class BatchTaskExecutorConfig {

    public static final String BATCH_TASK_EXECUTOR = "batchTaskExecutor";

    @Bean(name = BATCH_TASK_EXECUTOR)
    public ThreadPoolTaskExecutor batchTaskExecutor(BatchTaskProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getCorePoolSize());
        executor.setMaxPoolSize(properties.getMaxPoolSize());
        executor.setQueueCapacity(properties.getQueueCapacity());
        executor.setThreadNamePrefix("batch-task-");
        // 过载时快速拒绝，避免在调用方 Tomcat 线程中同步读取大文件拖垮接入层
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
