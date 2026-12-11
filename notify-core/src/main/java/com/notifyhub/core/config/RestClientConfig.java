package com.notifyhub.core.config;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 外部供应商独立 HTTP 连接池配置。
 *
 * <p>基于 Apache HttpClient 5 为 {@code VENDOR_A} 和 {@code VENDOR_B} 分别创建独立的
 * {@link PoolingHttpClientConnectionManager}、{@link CloseableHttpClient} 与 {@link RestClient}，
 * 避免主通道慢响应或连接泄漏打满全局连接池而拖垮备用通道。</p>
 */
@Configuration
@EnableConfigurationProperties(VendorProperties.class)
public class RestClientConfig {

    public static final String VENDOR_A_CONNECTION_MANAGER = "vendorAConnectionManager";
    public static final String VENDOR_B_CONNECTION_MANAGER = "vendorBConnectionManager";
    public static final String VENDOR_A_HTTP_CLIENT = "vendorAHttpClient";
    public static final String VENDOR_B_HTTP_CLIENT = "vendorBHttpClient";
    public static final String VENDOR_A_REST_CLIENT = "vendorARestClient";
    public static final String VENDOR_B_REST_CLIENT = "vendorBRestClient";

    @Bean(name = VENDOR_A_CONNECTION_MANAGER, destroyMethod = "close")
    public PoolingHttpClientConnectionManager vendorAConnectionManager(VendorProperties vendorProperties) {
        return buildConnectionManager(vendorProperties, vendorProperties.getVendorA());
    }

    @Bean(name = VENDOR_B_CONNECTION_MANAGER, destroyMethod = "close")
    public PoolingHttpClientConnectionManager vendorBConnectionManager(VendorProperties vendorProperties) {
        return buildConnectionManager(vendorProperties, vendorProperties.getVendorB());
    }

    @Bean(name = VENDOR_A_HTTP_CLIENT, destroyMethod = "close")
    public CloseableHttpClient vendorAHttpClient(
            @Qualifier(VENDOR_A_CONNECTION_MANAGER) PoolingHttpClientConnectionManager connectionManager,
            VendorProperties vendorProperties) {
        return buildHttpClient(connectionManager, vendorProperties, vendorProperties.getVendorA());
    }

    @Bean(name = VENDOR_B_HTTP_CLIENT, destroyMethod = "close")
    public CloseableHttpClient vendorBHttpClient(
            @Qualifier(VENDOR_B_CONNECTION_MANAGER) PoolingHttpClientConnectionManager connectionManager,
            VendorProperties vendorProperties) {
        return buildHttpClient(connectionManager, vendorProperties, vendorProperties.getVendorB());
    }

    @Bean(name = VENDOR_A_REST_CLIENT)
    public RestClient vendorARestClient(
            RestClient.Builder builder,
            @Qualifier(VENDOR_A_HTTP_CLIENT) CloseableHttpClient httpClient) {
        return buildRestClient(builder, httpClient);
    }

    @Bean(name = VENDOR_B_REST_CLIENT)
    public RestClient vendorBRestClient(
            RestClient.Builder builder,
            @Qualifier(VENDOR_B_HTTP_CLIENT) CloseableHttpClient httpClient) {
        return buildRestClient(builder, httpClient);
    }

    /**
     * 构建单个供应商专属的连接池管理器，显式限定总连接数、单路由上限及建连/读取超时。
     */
    public static PoolingHttpClientConnectionManager buildConnectionManager(
            VendorProperties vendorProperties,
            VendorProperties.HttpPoolProperties poolProperties) {
        VendorProperties.HttpPoolProperties pool =
                poolProperties != null ? poolProperties : new VendorProperties.HttpPoolProperties();
        int connectTimeoutMs = vendorProperties.resolveConnectTimeoutMs(pool);
        int readTimeoutMs = vendorProperties.resolveReadTimeoutMs(pool);
        int maxTotal = Math.max(1, pool.getMaxTotal());
        int maxPerRoute = Math.max(1, Math.min(pool.getMaxPerRoute(), maxTotal));
        int validateAfterInactivitySeconds = Math.max(1, pool.getValidateAfterInactivitySeconds());

        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
                .setSocketTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .setValidateAfterInactivity(TimeValue.ofSeconds(validateAfterInactivitySeconds))
                .build();

        return PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(connectionConfig)
                .setMaxConnTotal(maxTotal)
                .setMaxConnPerRoute(maxPerRoute)
                .build();
    }

    /**
     * 构建禁用隐式重试的独立 HttpClient，将重试与熔断切流控制权完全交由上层容灾链路。
     */
    public static CloseableHttpClient buildHttpClient(
            PoolingHttpClientConnectionManager connectionManager,
            VendorProperties vendorProperties,
            VendorProperties.HttpPoolProperties poolProperties) {
        VendorProperties.HttpPoolProperties pool =
                poolProperties != null ? poolProperties : new VendorProperties.HttpPoolProperties();
        int readTimeoutMs = vendorProperties.resolveReadTimeoutMs(pool);
        int connectionRequestTimeoutMs = Math.max(1, pool.getConnectionRequestTimeoutMs());
        int idleEvictSeconds = Math.max(1, pool.getIdleEvictSeconds());

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(connectionRequestTimeoutMs))
                .setResponseTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .build();

        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofSeconds(idleEvictSeconds))
                .build();
    }

    public static RestClient buildRestClient(RestClient.Builder builder, CloseableHttpClient httpClient) {
        HttpComponentsClientHttpRequestFactory requestFactory =
                new HttpComponentsClientHttpRequestFactory(httpClient);
        return builder.clone().requestFactory(requestFactory).build();
    }
}
