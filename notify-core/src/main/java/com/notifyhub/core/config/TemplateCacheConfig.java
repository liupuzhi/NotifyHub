package com.notifyhub.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 启用消息模板多级缓存配置绑定。
 */
@Configuration
@EnableConfigurationProperties(TemplateCacheProperties.class)
public class TemplateCacheConfig {
}
