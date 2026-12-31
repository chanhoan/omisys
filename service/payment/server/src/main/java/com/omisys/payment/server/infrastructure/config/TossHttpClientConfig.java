package com.omisys.payment.server.infrastructure.config;

import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.springframework.boot.autoconfigure.web.client.RestTemplateBuilderConfigurer;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

import java.util.concurrent.TimeUnit;

@Configuration
public class TossHttpClientConfig {

    // HttpClient 기본값은 같은 서버로 5개뿐이라 결제가 줄을 선다. DB 커넥션 풀(30)보다 커야 여기서 막히지 않는다
    static final int MAX_CONNECTIONS = 50;

    @Bean
    public RestTemplateBuilder restTemplateBuilder(RestTemplateBuilderConfigurer configurer) {
        return configurer.configure(new RestTemplateBuilder())
                .requestFactory(TossHttpClientConfig::requestFactory);
    }

    static HttpComponentsClientHttpRequestFactory requestFactory(ClientHttpRequestFactorySettings settings) {
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnPerRoute(MAX_CONNECTIONS)
                .setMaxConnTotal(MAX_CONNECTIONS);
        if (settings.readTimeout() != null) {
            connections.setDefaultSocketConfig(SocketConfig.custom()
                    .setSoTimeout((int) settings.readTimeout().toMillis(), TimeUnit.MILLISECONDS)
                    .build());
        }
        var factory = new HttpComponentsClientHttpRequestFactory(
                HttpClients.custom().useSystemProperties().setConnectionManager(connections.build()).build());
        if (settings.connectTimeout() != null) {
            factory.setConnectTimeout(settings.connectTimeout());
        }
        return factory;
    }
}
