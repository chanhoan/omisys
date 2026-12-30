package com.omisys.delivery.server.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.delivery.server.application.service.DeliveryService;
import com.omisys.delivery.server.domain.model.Delivery;
import com.omisys.delivery.server.domain.model.vo.Courier;
import com.omisys.delivery.server.domain.model.vo.DeliveryState;
import com.omisys.delivery.server.domain.repository.DeliveryRepository;
import com.omisys.delivery.server.domain.repository.DeliveryTrackingHistoryRepository;
import com.omisys.delivery.server.exception.DeliveryException;
import com.omisys.delivery.server.infrastructure.repository.OutboxEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.annotation.KafkaListener;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OrderStatusChangedConsumerTest {

    private final DeliveryRepository deliveryRepository = mock(DeliveryRepository.class);
    private final DeliveryTrackingHistoryRepository historyRepository = mock(DeliveryTrackingHistoryRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final OrderStatusChangedConsumer consumer = new OrderStatusChangedConsumer(
            new DeliveryService(deliveryRepository, historyRepository, outboxRepository, new ObjectMapper()),
            new ObjectMapper());

    @Test
    @DisplayName("주문이 취소되면 배송 준비중인 배송을 취소하고 알림은 다시 내지 않는다")
    void canceledOrder_cancelsReadyDelivery() {
        Delivery delivery = existing(Delivery.create(10L, 1L));

        consumer.consume(event("주문 취소", "true"));

        assertThat(delivery.getState()).isEqualTo(DeliveryState.CANCELED);
        verify(historyRepository).save(any());
        verifyNoInteractions(outboxRepository);
    }

    @Test
    @DisplayName("같은 취소 이벤트가 다시 와도 변화가 없다")
    void canceledOrder_redelivered_isIdempotent() {
        existing(Delivery.create(10L, 1L));

        consumer.consume(event("주문 취소", "true"));
        consumer.consume(event("주문 취소", "true"));

        verify(historyRepository, times(1)).save(any());
        verify(deliveryRepository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "null"})
    @DisplayName("배송이 아직 없으면 취소 상태로 남겨 늦은 결제 이벤트가 배송을 만들지 못하게 한다")
    void canceledOrder_withoutDelivery_storesCanceled(String paid) {
        when(deliveryRepository.findIdByOrderId(10L)).thenReturn(Optional.empty());

        consumer.consume(event("주문 취소", paid));

        ArgumentCaptor<Delivery> saved = ArgumentCaptor.forClass(Delivery.class);
        verify(deliveryRepository).save(saved.capture());
        assertThat(saved.getValue().getState()).isEqualTo(DeliveryState.CANCELED);
        assertThat(saved.getValue().getOrderId()).isEqualTo(10L);
        assertThat(saved.getValue().getUserId()).isEqualTo(1L);
        verifyNoInteractions(outboxRepository);
    }

    @Test
    @DisplayName("결제된 적 없는 주문의 취소는 배송 행을 남기지 않는다")
    void neverPaidOrder_leavesNoDelivery() {
        when(deliveryRepository.findIdByOrderId(10L)).thenReturn(Optional.empty());

        consumer.consume(event("주문 취소", "false"));

        verify(deliveryRepository).findIdByOrderId(10L);
        verify(deliveryRepository, never()).save(any());
    }

    @Test
    @DisplayName("이미 배송중이면 상태를 바꾸지 않는다")
    void shippingDelivery_isUntouched() {
        Delivery delivery = Delivery.create(10L, 1L);
        delivery.startShipping(Courier.values()[0], "INV");
        existing(delivery);

        consumer.consume(event("주문 취소", "true"));

        verify(deliveryRepository).findByIdForUpdate(5L);
        assertThat(delivery.getState()).isEqualTo(DeliveryState.SHIPPING);
        verifyNoInteractions(historyRepository, outboxRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"주문 완료", "배송중", "CANCELED", "SHIPPING"})
    @DisplayName("다른 주문 상태와 delivery가 직접 낸 이벤트는 무시한다")
    void otherStates_areIgnored(String state) {
        consumer.consume(event(state, "null"));

        verifyNoInteractions(deliveryRepository, historyRepository, outboxRepository);
    }

    @Test
    @DisplayName("해석할 수 없는 메시지는 예외로 넘겨 재시도·DLT로 보낸다")
    void invalidMessage_throws() {
        assertThatThrownBy(() -> consumer.consume("{bad")).isInstanceOf(DeliveryException.class);
    }

    @Test
    @DisplayName("알림 서비스와 다른 전용 컨슈머 그룹으로 구독한다")
    void usesOwnConsumerGroup() throws Exception {
        KafkaListener listener = OrderStatusChangedConsumer.class
                .getMethod("consume", String.class).getAnnotation(KafkaListener.class);

        assertThat(listener).isNotNull();
        assertThat(listener.topics()).containsExactly(KafkaTopicConstant.ORDER_STATUS_CHANGED);
        assertThat(listener.groupId()).isEqualTo("delivery-order-status-group");
    }

    private Delivery existing(Delivery delivery) {
        when(deliveryRepository.findIdByOrderId(10L)).thenReturn(Optional.of(5L));
        when(deliveryRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(delivery));
        return delivery;
    }

    private String event(String state, String paid) {
        return "{\"orderId\":10,\"userId\":1,\"orderState\":\"" + state
                + "\",\"displayProductName\":\"상품\",\"totalQuantity\":1,\"paid\":" + paid + "}";
    }
}
