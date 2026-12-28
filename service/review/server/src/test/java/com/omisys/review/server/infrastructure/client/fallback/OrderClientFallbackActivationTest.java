package com.omisys.review.server.infrastructure.client.fallback;

import com.omisys.review.server.infrastructure.client.OrderClient;
import com.omisys.review.server.exception.ReviewException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportSelector;
import org.springframework.core.type.AnnotationMetadata;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        classes = OrderClientFallbackActivationTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                // application.yml 의 configserver: import 를 피하려고 아예 읽지 않는다.
                "spring.config.name=feign-fallback-test",
                "spring.cloud.config.enabled=false",
                "spring.cloud.openfeign.circuitbreaker.enabled=true",
                "spring.cloud.openfeign.client.config.order.url=http://localhost:1"
        })
class OrderClientFallbackActivationTest {

    @Autowired
    private OrderClient client;

    @Test
    @DisplayName("order 서비스 호출 실패 시 fallback 이 ReviewException 을 던진다")
    void fallbackFires() {
        assertThatThrownBy(() -> client.isPurchaseConfirmed(1L, 1L))
                .isInstanceOf(ReviewException.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableFeignClients(clients = OrderClient.class)
    @Import({OrderClientFallback.class, Resilience4jSelector.class})
    @ImportAutoConfiguration({
            FeignAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class,
            JacksonAutoConfiguration.class
    })
    static class Config {
    }

    // 이름으로 불러와야 circuitbreaker starter 가 없어도 컴파일되고, 테스트가 fallback 미동작으로 실패한다.
    static class Resilience4jSelector implements ImportSelector {
        @Override
        public String[] selectImports(AnnotationMetadata metadata) {
            return ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader())
                    .getCandidates().stream()
                    .filter(candidate -> candidate.contains("resilience4j"))
                    .toArray(String[]::new);
        }
    }
}
