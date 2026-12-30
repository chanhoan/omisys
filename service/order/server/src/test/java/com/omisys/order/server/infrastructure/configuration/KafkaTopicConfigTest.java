package com.omisys.order.server.infrastructure.configuration;

import com.omisys.common.domain.entity.KafkaTopicConstant;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaTopicConfigTest {

    private final KafkaTopicConfig config = new KafkaTopicConfig();

    @Test
    @DisplayName("사전예약 토픽과 DLT는 같은 6개 파티션이다. DLT 발행은 원본 파티션 번호를 그대로 쓴다")
    void preOrderTopicsHaveSamePartitionCount() {
        NewTopic topic = config.preOrderTopic();
        NewTopic deadLetter = config.preOrderDeadLetterTopic();

        assertThat(topic.name()).isEqualTo(KafkaTopicConstant.PROCESS_PREORDER);
        assertThat(deadLetter.name()).isEqualTo(KafkaTopicConstant.PROCESS_PREORDER_DLT);
        assertThat(topic.numPartitions()).isEqualTo(6);
        assertThat(deadLetter.numPartitions()).isEqualTo(topic.numPartitions());
        assertThat(topic.replicationFactor()).isEqualTo((short) 1);
        assertThat(deadLetter.replicationFactor()).isEqualTo((short) 1);
    }
}
