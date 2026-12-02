package com.notifyhub.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * HTTP 客户端配置。
 */
@Configuration
@EnableConfigurationProperties(VendorProperties.class)
public class RestClientConfig {

    /**
     * 供 V1 同步调用外部供应商使用的 RestClient。
     */
    @Bean
    public RestClient vendorRestClient(RestClient.Builder builder, VendorProperties vendorProperties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(vendorProperties.getConnectTimeoutMs());
        requestFactory.setReadTimeout(vendorProperties.getReadTimeoutMs());
        return builder.requestFactory(requestFactory).build();
    }
}
