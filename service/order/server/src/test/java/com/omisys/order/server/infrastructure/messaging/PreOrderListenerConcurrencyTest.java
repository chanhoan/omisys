package com.omisys.order.server.infrastructure.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PreOrderListenerConcurrencyTest {

    @Test
    @DisplayName("사전예약 리스너만 파티션 수만큼 병렬로 읽고 나머지 리스너는 1개로 둔다")
    void onlyPreOrderConsumerIsConcurrent() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        Map<String, String> concurrency = new HashMap<>();
        for (BeanDefinition bean : scanner.findCandidateComponents("com.omisys.order.server")) {
            for (Method method : ClassUtils.resolveClassName(bean.getBeanClassName(), null).getDeclaredMethods()) {
                KafkaListener listener = method.getAnnotation(KafkaListener.class);
                if (listener != null) {
                    concurrency.put(method.getDeclaringClass().getSimpleName() + "." + method.getName(),
                            listener.concurrency());
                }
            }
        }

        // 빈 문자열은 컨테이너 팩토리의 기본값(1)이다
        assertThat(concurrency).hasSizeGreaterThan(1).containsEntry("PreOrderConsumer.consume", "6");
        assertThat(concurrency.entrySet())
                .filteredOn(entry -> !entry.getKey().equals("PreOrderConsumer.consume"))
                .allSatisfy(entry -> assertThat(entry.getValue()).isEmpty());
    }
}
