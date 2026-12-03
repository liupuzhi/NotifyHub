package com.notifyhub.mock.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模拟供应商异步回调线程池与 HTTP 客户端配置。
 */
@Configuration
@EnableConfigurationProperties(MockVendorProperties.class)
public class MockAsyncConfig {

    /**
     * 回调 notify-core 使用的 RestClient。
     */
    @Bean
    public RestClient callbackRestClient(RestClient.Builder builder, MockVendorProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getCallbackConnectTimeoutMs());
        requestFactory.setReadTimeout(properties.getCallbackReadTimeoutMs());
        return builder.requestFactory(requestFactory).build();
    }

    /**
     * 仅负责延迟触发的定时调度器（不阻塞在网络 I/O 上）。
     */
    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService callbackScheduler(MockVendorProperties properties) {
        int threads = Math.max(1, properties.getCallbackExecutor().getSchedulerThreads());
        return Executors.newScheduledThreadPool(threads, daemonThreadFactory("mock-callback-timer-"));
    }

    /**
     * 实际执行异步回调 HTTP 请求的工作线程池。
     */
    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService callbackExecutor(MockVendorProperties properties) {
        MockVendorProperties.CallbackExecutorProperties poolProps = properties.getCallbackExecutor();
        int coreSize = Math.max(1, poolProps.getCorePoolSize());
        int maxSize = Math.max(coreSize, poolProps.getMaxPoolSize());
        int capacity = Math.max(100, poolProps.getQueueCapacity());
        return new ThreadPoolExecutor(
                coreSize,
                maxSize,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(capacity),
                daemonThreadFactory("mock-callback-worker-"),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    private ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + seq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }
}
