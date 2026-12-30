package com.omisys.order.server.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.order.server.application.service.OrderCreateService;
import com.omisys.order.server.application.service.PreOrderSlotService;
import com.omisys.order.server.domain.model.PreOrderReservation;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.order.server.domain.repository.PreOrderReservationRepository;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.configuration.KafkaErrorHandlerConfig;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import org.apache.commons.logging.LogFactory;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.core.log.LogAccessor;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.SerializationUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 실제 DefaultErrorHandler와 DLT 발행기로, 계속 실패하는 사전예약이 슬롯 반환까지 가고 뒤 레코드가 처리되는지 확인한다. */
class PreOrderDeadLetterTest {

    private static final String TOPIC = KafkaTopicConstant.PROCESS_PREORDER;
    private static final int MAX_DELIVERIES = 20;

    private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();
    private final OrderCreateService orderCreateService = mock(OrderCreateService.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final PreOrderReservationRepository reservationRepository = mock(PreOrderReservationRepository.class);
    private final Map<String, PreOrderReservation> reservations = new HashMap<>();

    private final PreOrderSlotService slotService =
            new PreOrderSlotService(orderRepository, reservationRepository, outboxRepository, objectMapper);
    private final PreOrderConsumer consumer =
            new PreOrderConsumer(orderCreateService, objectMapper, reservationRepository, slotService);
    private final PreOrderDltConsumer dltConsumer = new PreOrderDltConsumer(slotService, objectMapper);

    private final List<ProducerRecord<?, byte[]>> published = new ArrayList<>();
    private final DefaultErrorHandler errorHandler =
            new KafkaErrorHandlerConfig(new KafkaTemplate<>(new RecordingProducerFactory(Map.of()))).defaultErrorHandler();

    @BeforeEach
    void setUp() {
        when(reservationRepository.existsById(anyString()))
                .thenAnswer(inv -> reservations.containsKey(inv.<String>getArgument(0)));
        when(reservationRepository.saveAndFlush(any())).thenAnswer(inv -> {
            PreOrderReservation reservation = inv.getArgument(0);
            reservations.put(reservation.getReservationId(), reservation);
            return reservation;
        });
        when(orderCreateService.createOrder(eq(2L), any())).thenReturn(OrderCreateResponse.of(200L, "url"));
        when(orderCreateService.createOrder(eq(1L), any()))
                .thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));
    }

    @Test
    @DisplayName("주문 생성이 계속 실패하면 재시도 3회 뒤 DLT로 가서 슬롯을 한 번 돌려주고, 다음 사전예약이 처리된다")
    void persistentFailure_releasesSlotOnce_andNextIsProcessed() throws Exception {
        run(TOPIC, payload("r-1", 1L), payload("r-2", 2L));

        verify(orderCreateService, times(4)).createOrder(eq(1L), any());
        verify(orderCreateService, times(1)).createOrder(eq(2L), any());
        assertThat(published).hasSize(1);
        assertThat(published.get(0).topic()).isEqualTo(KafkaTopicConstant.PROCESS_PREORDER_DLT);

        String deadLetter = new String(published.get(0).value(), StandardCharsets.UTF_8);
        run(KafkaTopicConstant.PROCESS_PREORDER_DLT, deadLetter, deadLetter);

        assertReleased("r-1", 1L);
        // 같은 예약이 뒤늦게 다시 와도 슬롯 없는 주문은 만들지 않는다
        run(TOPIC, payload("r-1", 1L));
        verify(orderCreateService, times(4)).createOrder(eq(1L), any());
    }

    @Test
    @DisplayName("JSON 문자열로 한 번 더 감싸인 DLT 레코드도 해석해 슬롯을 돌려준다")
    void doubleEncodedDeadLetter_releasesSlot() throws Exception {
        dltConsumer.consume(objectMapper.writeValueAsString(payload("r-1", 1L)));

        assertReleased("r-1", 1L);
    }

    @Test
    @DisplayName("실패한 레코드가 중복 전달이고 유효한 주문이 이미 있으면 슬롯을 돌려주지 않는다")
    void livePreOrder_keepsSlot() throws Exception {
        when(orderRepository.existsByUserIdAndTypeAndStateNotAndOrderProducts_ProductId(eq(1L), any(), any(), any()))
                .thenReturn(true);
        run(KafkaTopicConstant.PROCESS_PREORDER_DLT, payload("r-1", 1L));

        reservations.put("r-2", new PreOrderReservation("r-2", 5L, 2L));
        run(KafkaTopicConstant.PROCESS_PREORDER_DLT, payload("r-2", 2L));

        verify(outboxRepository, never()).save(any());
    }

    @Test
    @DisplayName("역직렬화할 수 없는 레코드도 원문 그대로 DLT에 발행되고 다음 레코드를 막지 않는다")
    void undeserializable_isPublished_andNextIsProcessed() throws Exception {
        runRecords(List.of(undeserializable("not json"), record(TOPIC, 1, payload("r-2", 2L))));

        assertThat(published).hasSize(1);
        assertThat(published.get(0).value()).isEqualTo("not json".getBytes(StandardCharsets.UTF_8));
        verify(orderCreateService).createOrder(eq(2L), any());

        run(KafkaTopicConstant.PROCESS_PREORDER_DLT, "not json", "null", "{}", payload(null, 1L), payload("r-3", 3L));
        assertReleased("r-3", 3L);
        assertThat(published).hasSize(1);
    }

    @Test
    @DisplayName("슬롯 반환이 실패하면 기본 재시도 횟수를 넘겨도 포기하지 않고 성공할 때까지 되풀이한다")
    void failedRelease_isRetriedUntilSuccess() throws Exception {
        IllegalStateException down = new IllegalStateException("db down");
        when(outboxRepository.save(any())).thenThrow(down, down, down, down, down, down).thenReturn(null);

        run(KafkaTopicConstant.PROCESS_PREORDER_DLT, payload("r-1", 1L));

        verify(outboxRepository, times(7)).save(any());
        assertThat(published).isEmpty();
        assertThat(reservations).containsKey("r-1");
    }

    private void assertReleased(String reservationId, long userId) throws Exception {
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository, times(1)).save(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(KafkaTopicConstant.ERROR_IN_PROCESS_PREORDER);
        assertThat(objectMapper.readValue(event.getValue().getPayload(), PreOrderReservationDto.class))
                .isEqualTo(new PreOrderReservationDto(reservationId, 5L, userId));
    }

    private void run(String topic, String... payloads) {
        List<ConsumerRecord<?, ?>> records = new ArrayList<>();
        for (String payload : payloads) {
            records.add(record(topic, records.size(), payload));
        }
        runRecords(records);
    }

    /** 컨테이너의 레코드 처리 순서를 따른다. 실패하면 남은 레코드를 오류 처리기에 넘기고, 처리기가 옮긴 위치부터 다시 읽는다. */
    private void runRecords(List<ConsumerRecord<?, ?>> records) {
        TopicPartition partition = new TopicPartition(records.get(0).topic(), 0);
        MockConsumer<Object, Object> kafka = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
        kafka.assign(List.of(partition));
        // 멈춘 컨테이너로 보이면 처리기가 재시도 간격을 끝까지 기다리지 않는다
        MessageListenerContainer container = mock(MessageListenerContainer.class);

        int position = 0;
        for (int delivery = 0; position < records.size(); delivery++) {
            assertThat(delivery).as("같은 레코드를 끝없이 되풀이한다").isLessThan(MAX_DELIVERIES);
            try {
                deliver(records.get(position));
                position++;
            } catch (Exception e) {
                kafka.seek(partition, records.size());
                try {
                    errorHandler.handleRemaining(e, List.copyOf(records.subList(position, records.size())), kafka, container);
                } catch (KafkaException retry) {
                    // 재시도할 레코드가 남았다는 뜻이다. 위치는 이미 되돌려져 있다
                }
                position = (int) kafka.position(partition);
            }
        }
    }

    private void deliver(ConsumerRecord<?, ?> record) throws Exception {
        DeserializationException failure = SerializationUtils.getExceptionFromHeader(
                record, SerializationUtils.VALUE_DESERIALIZER_EXCEPTION_HEADER,
                new LogAccessor(LogFactory.getLog(getClass())));
        if (failure != null) {
            throw failure;
        }
        Map<String, PreOrderReservation> before = new HashMap<>(reservations);
        try {
            if (record.topic().equals(TOPIC)) {
                consumer.consume((String) record.value(), (String) record.key());
            } else {
                dltConsumer.consume((String) record.value());
            }
        } catch (Exception e) {
            // 트랜잭션 롤백
            reservations.clear();
            reservations.putAll(before);
            throw e;
        }
    }

    private static ConsumerRecord<?, ?> record(String topic, int offset, String payload) {
        String key = payload.replaceAll("(?s).*\"userId\":(\\d+).*", "$1");
        return new ConsumerRecord<>(topic, 0, offset, key, payload);
    }

    private static ConsumerRecord<?, ?> undeserializable(String raw) {
        RecordHeaders headers = new RecordHeaders();
        Object value = new ErrorHandlingDeserializer<>(new JsonDeserializer<>())
                .deserialize(TOPIC, headers, raw.getBytes(StandardCharsets.UTF_8));
        return new ConsumerRecord<>(TOPIC, 0, 0, 0L, TimestampType.CREATE_TIME, 0, 0, "1", value, headers, Optional.empty());
    }

    private static String payload(String reservationId, long userId) {
        return "{\"orderType\":\"PREORDER\",\"orderProductInfos\":[{\"productId\":\"p1\",\"quantity\":1,"
                + "\"userCouponId\":null}],\"pointPrice\":0,\"addressId\":1,\"preOrderId\":5,\"userId\":" + userId
                + ",\"reservationId\":" + (reservationId == null ? "null" : "\"" + reservationId + "\"") + "}";
    }

    /** 설정된 값 직렬화기(지정이 없으면 Boot 기본값인 String)를 실제로 거쳐 발행된 바이트를 남긴다. */
    private class RecordingProducerFactory extends DefaultKafkaProducerFactory<String, Object> {

        RecordingProducerFactory(Map<String, Object> configs) {
            super(configs);
        }

        @Override
        public ProducerFactory<String, Object> copyWithConfigurationOverride(Map<String, Object> overrides) {
            return new RecordingProducerFactory(overrides);
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public Producer<String, Object> createProducer() {
            Serializer<Object> value = (Serializer) (getConfigurationProperties().get(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG)
                    == ByteArraySerializer.class ? new ByteArraySerializer() : new StringSerializer());
            return new MockProducer<String, Object>(true, new StringSerializer(), value) {
                @Override
                public synchronized Future<RecordMetadata> send(
                        ProducerRecord<String, Object> record, Callback callback) {
                    byte[] bytes = value.serialize(record.topic(), record.value());
                    published.add(new ProducerRecord<>(record.topic(), record.partition(), record.key(), bytes));
                    return super.send(record, callback);
                }
            };
        }
    }
}
