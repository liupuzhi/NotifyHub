package com.notifyhub.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 启用中间态扫尾、消息有效发送期（TTL）与供应商主动反查配置绑定。
 */
@Configuration
@EnableConfigurationProperties(StatusReaperProperties.class)
public class StatusReaperConfig {
}
