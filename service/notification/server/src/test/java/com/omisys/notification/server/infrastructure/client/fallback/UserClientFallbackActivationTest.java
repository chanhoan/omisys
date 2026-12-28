package com.omisys.notification.server.infrastructure.client.fallback;

import com.omisys.notification.server.infrastructure.client.UserClient;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = UserClientFallbackActivationTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                // application.yml 의 configserver: import 를 피하려고 아예 읽지 않는다.
                "spring.config.name=feign-fallback-test",
                "spring.cloud.config.enabled=false",
                "spring.cloud.openfeign.circuitbreaker.enabled=true",
                "spring.cloud.openfeign.client.config.user.url=http://localhost:1"
        })
class UserClientFallbackActivationTest {

    @Autowired
    private UserClient client;

    @Test
    @DisplayName("user 서비스 호출 실패 시 fallback 이 null 을 반환한다")
    void fallbackFires() {
        assertThat(client.getNotificationInfo(1L)).isNull();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableFeignClients(clients = UserClient.class)
    @Import({UserClientFallback.class, Resilience4jSelector.class})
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
