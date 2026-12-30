package com.omisys.order.server.infrastructure.configuration;

import com.omisys.common.domain.entity.KafkaTopicConstant;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** KafkaAdmin이 기동할 때 토픽을 만들고, 파티션이 모자라면 늘린다. 브로커에 닿지 않으면 다음 기동까지 다시 시도하지 않는다. */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic preOrderTopic() {
        return preOrderTopic(KafkaTopicConstant.PROCESS_PREORDER);
    }

    @Bean
    public NewTopic preOrderDeadLetterTopic() {
        return preOrderTopic(KafkaTopicConstant.PROCESS_PREORDER_DLT);
    }

    // 브로커가 한 대라 복제본은 1이다
    private NewTopic preOrderTopic(String name) {
        return TopicBuilder.name(name).partitions(KafkaTopicConstant.PREORDER_PARTITIONS).replicas(1).build();
    }
}
