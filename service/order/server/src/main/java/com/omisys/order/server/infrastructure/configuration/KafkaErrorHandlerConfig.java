package com.omisys.order.server.infrastructure.configuration;

import com.omisys.common.domain.entity.KafkaTopicConstant;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.FixedBackOff;

import java.util.LinkedHashMap;
import java.util.Map;

@Configuration
@RequiredArgsConstructor
public class KafkaErrorHandlerConfig {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    /**
     * 소비 실패 시 ExponentialBackOff로 3회 재시도 후 DLT로 라우팅.
     * DLT 토픽명: 원본 토픽 + ".DLT" (파티션 유지)
     * 재시도 간격: 1s → 2s → 4s (최대 10s)
     */
    @Bean
    public DefaultErrorHandler defaultErrorHandler() {
        // 역직렬화에 실패한 레코드의 값은 byte[]다. String 직렬화기로 보내면 DLT 발행이 실패해 같은 레코드를 끝없이 되풀이한다
        var bytesTemplate = new KafkaTemplate<>(kafkaTemplate.getProducerFactory(),
                Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class));
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, bytesTemplate);
        templates.put(Object.class, kafkaTemplate);
        var recoverer = new DeadLetterPublishingRecoverer(templates,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition()));

        var backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000L);

        var handler = new DefaultErrorHandler(recoverer, backOff);
        // 슬롯 반환은 여기서 포기하면 다시 처리할 곳이 없으므로 성공할 때까지 재시도한다
        handler.setBackOffFunction((record, ex) -> KafkaTopicConstant.PROCESS_PREORDER_DLT.equals(record.topic())
                ? new FixedBackOff(5_000L, FixedBackOff.UNLIMITED_ATTEMPTS) : null);
        return handler;
    }

    /**
     * 기본 KafkaListenerContainerFactory에 DefaultErrorHandler 주입.
     * Spring Boot 자동 구성 factory를 오버라이드한다.
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> kafkaListenerContainerFactory(
            ConsumerFactory<String, Object> consumerFactory,
            DefaultErrorHandler defaultErrorHandler) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, Object>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(defaultErrorHandler);
        return factory;
    }
}
