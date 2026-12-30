package com.omisys.product.application.preorder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.product.domain.repository.redis.RedisRepository;
import com.omisys.product.infrastructure.configuration.KafkaErrorHandlerConfig;
import com.omisys.product.infrastructure.messaging.PreOrderReleaseConsumer;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 반환 이벤트가 Redis 슬롯을 정확히 한 번 놓는지 확인한다. */
class PreOrderReleaseTest {

    private static final long PRE_ORDER_ID = 10L;
    private static final long USER_ID = 777L;

    private final InMemoryRedis redis = new InMemoryRedis();
    private final DistributedLockComponent lock = mock(DistributedLockComponent.class);
    private final PreOrderRedisService redisService = new PreOrderRedisService(redis);
    private final PreOrderReleaseConsumer consumer = new PreOrderReleaseConsumer(
            new PreOrderLockService(redisService, mock(PreOrderCacheService.class), lock), new ObjectMapper());

    @BeforeEach
    void setUp() {
        doAnswer(inv -> {
            inv.<Runnable>getArgument(3).run();
            return null;
        }).when(lock).execute(anyString(), anyLong(), anyLong(), any(Runnable.class));
        redisService.preOrder(PRE_ORDER_ID, USER_ID, "r-1");
    }

    @Test
    @DisplayName("예약이 끝나면 슬롯을 놓아 다시 예약할 수 있다")
    void release_freesSlot() throws Exception {
        consumer.consume(event("r-1"));

        assertThat(redis.slots()).isEmpty();
    }

    @Test
    @DisplayName("JSON 문자열로 한 번 더 감싸여 온 이벤트도 해석한다")
    void release_doubleEncoded() throws Exception {
        consumer.consume(new ObjectMapper().writeValueAsString(event("r-1")));

        assertThat(redis.slots()).isEmpty();
    }

    @Test
    @DisplayName("같은 반환 이벤트가 다시 와도 그사이 새로 잡은 슬롯은 놓지 않는다")
    void release_duplicate_keepsNewReservation() throws Exception {
        consumer.consume(event("r-1"));
        redisService.preOrder(PRE_ORDER_ID, USER_ID, "r-2");

        consumer.consume(event("r-1"));

        assertThat(redis.slots()).containsExactly("777");
        consumer.consume(event("r-2"));
        assertThat(redis.slots()).isEmpty();
    }

    @Test
    @DisplayName("락이나 Redis가 실패하면 예외로 알려 재시도되게 한다")
    void release_failure_isRethrown() {
        doThrow(new IllegalStateException("lock")).when(lock).execute(anyString(), anyLong(), anyLong(), any());

        assertThatThrownBy(() -> consumer.consume(event("r-1"))).isInstanceOf(IllegalStateException.class);
        assertThat(redis.slots()).containsExactly("777");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "null", "{}", "{\"reservationId\":\"r-1\"}"})
    @DisplayName("해석할 수 없는 이벤트는 건너뛰어 뒤 이벤트를 막지 않는다")
    void release_unparseable_isSkipped(String payload) {
        consumer.consume(payload);

        verifyNoInteractions(lock);
    }

    @Test
    @DisplayName("반환이 계속 실패해도 DLT로 버리지 않고 재시도한다")
    void release_isNeverGivenUp() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        DefaultErrorHandler handler = new KafkaErrorHandlerConfig(kafkaTemplate).defaultErrorHandler();
        var record = new ConsumerRecord<Object, Object>(KafkaTopicConstant.ERROR_IN_PROCESS_PREORDER, 0, 0, "777", "{}");

        for (int attempt = 0; attempt < 6; attempt++) {
            // 멈춘 컨테이너로 보이면 처리기가 재시도 간격을 끝까지 기다리지 않는다
            assertThatThrownBy(() -> handler.handleRemaining(new IllegalStateException("redis down"), List.of(record),
                    mock(Consumer.class), mock(MessageListenerContainer.class))).isInstanceOf(KafkaException.class);
        }
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    private static String event(String reservationId) throws Exception {
        return new ObjectMapper().writeValueAsString(new PreOrderReservationDto(reservationId, PRE_ORDER_ID, USER_ID));
    }

    private static class InMemoryRedis extends RedisRepository {
        private final Map<String, Set<String>> sets = new HashMap<>();
        private final Map<String, String> hashes = new HashMap<>();

        InMemoryRedis() {
            super(null);
        }

        Set<String> slots() {
            return sets.get("preorder.request.10");
        }

        @Override
        public Long sAdd(String key, String value) {
            return sets.computeIfAbsent(key, k -> new HashSet<>()).add(value) ? 1L : 0L;
        }

        @Override
        public Long sRem(String key, String value) {
            return sets.get(key).remove(value) ? 1L : 0L;
        }

        @Override
        public void hSet(String key, String field, String value) {
            hashes.put(key + field, value);
        }

        @Override
        public String hGet(String key, String field) {
            return hashes.get(key + field);
        }

        @Override
        public void hDel(String key, String field) {
            hashes.remove(key + field);
        }
    }
}
