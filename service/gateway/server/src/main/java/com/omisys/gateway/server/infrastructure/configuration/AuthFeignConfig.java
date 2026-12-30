package com.omisys.gateway.server.infrastructure.configuration;

import feign.Logger;
import feign.codec.Decoder;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.context.annotation.Bean;

public class AuthFeignConfig {

    @Bean
    public Decoder feignDecoder() {
        // SpringDecoder 는 응답마다 getObject() 를 부르므로, 비싼 변환기 생성은 여기서 한 번만 한다.
        HttpMessageConverters messageConverters = new HttpMessageConverters();
        return new SpringDecoder(() -> messageConverters);
    }

    @Bean
    public Logger.Level feignLoggerLevel() {
        return Logger.Level.FULL;
    }
}
