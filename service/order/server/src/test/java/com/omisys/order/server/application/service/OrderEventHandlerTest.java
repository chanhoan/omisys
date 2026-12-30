package com.omisys.order.server.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.OrderProduct;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.event.PaymentCompletedEvent;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderEventHandlerTest {

    @Mock private OrderService orderService;
    @Mock private OutboxEventRepository outboxEventRepository;

    @InjectMocks private OrderEventHandler orderEventHandler;

    @Spy private ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("handlePaymentCompleteEvent: success=true면 주문 상태를 COMPLETE로 전이한다")
    void handlePaymentCompleteEvent_success() throws Exception {
        // given
        PaymentCompletedEvent event = new PaymentCompletedEvent();
        event.setOrderId(10L);
        event.setUserId(1L);
        event.setPaymentId(77L);
        event.setSuccess(true);

        String json = objectMapper.writeValueAsString(event);

        Order order = mock(Order.class);
        when(orderService.lockOrder(10L)).thenReturn(order);
        OrderProduct orderProduct = mock(OrderProduct.class);
        when(order.getState()).thenReturn(OrderState.PENDING_PAYMENT);
        when(orderProduct.getProductName()).thenReturn("테스트상품");
        when(order.getOrderId()).thenReturn(10L);
        when(order.getOrderProducts()).thenReturn(List.of(orderProduct));
        when(order.getTotalQuantity()).thenReturn(1);

        // when
        orderEventHandler.handlePaymentCompleteEvent(json);

        // then
        verify(order).complete();
        verify(order).setPaymentId(77L);
        // 성공 케이스에서는 cancelOrder가 호출되면 안 된다.
        verify(orderService, never()).cancelOrder(anyLong(), anyLong());

        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(KafkaTopicConstant.ORDER_STATUS_CHANGED);
        assertThat(captor.getValue().getMessageKey()).isEqualTo("1");
    }

    @Test
    @DisplayName("handlePaymentCompleteEvent: success=false면 cancelOrder로 보상 흐름을 탄다")
    void handlePaymentCompleteEvent_fail() throws Exception {
        // given
        PaymentCompletedEvent event = new PaymentCompletedEvent();
        event.setOrderId(10L);
        event.setUserId(1L);
        event.setSuccess(false);

        String json = objectMapper.writeValueAsString(event);

        // when
        orderEventHandler.handlePaymentCompleteEvent(json);

        // then
        verify(orderService).cancelOrder(1L, 10L);
        verify(orderService, never()).lockOrder(anyLong());
        verify(outboxEventRepository, never()).save(any());
    }

    @Test
    @DisplayName("handlePaymentCompleteEvent: JSON 파싱 실패 시 EVENT_PROCESSING_FAILED 예외로 감싼다")
    void handlePaymentCompleteEvent_invalid_json() {
        // given
        String invalidJson = "{not-valid-json";

        // when & then
        assertThatThrownBy(() -> orderEventHandler.handlePaymentCompleteEvent(invalidJson))
                .isInstanceOf(OrderException.class);
    }

    @Test
    @DisplayName("이미 완료된 주문의 중복 결제 이벤트는 무시한다")
    void handlePaymentCompleteEvent_duplicate_isIgnored() {
        Order order = mock(Order.class);
        when(order.getState()).thenReturn(OrderState.SHIPPING);
        when(orderService.lockOrder(10L)).thenReturn(order);

        orderEventHandler.handlePaymentCompleteEvent("{\"orderId\":10,\"paymentId\":77,\"userId\":1,\"success\":true}");

        verify(order, never()).complete();
        verify(order, never()).setPaymentId(any());
        verify(orderService, never()).refundPayment(any());
        verifyNoInteractions(outboxEventRepository);
    }

    @ParameterizedTest
    @EnumSource(value = OrderState.class, names = {"SHIPPING", "DELIVERED"})
    @DisplayName("배송 서비스의 배송 시작·완료 이벤트를 주문에 반영한다")
    void handleDeliveryStatusEvent_applies(OrderState state) {
        orderEventHandler.handleDeliveryStatusEvent("{\"orderId\":10,\"userId\":1,\"orderState\":\"" + state + "\","
                + "\"displayProductName\":null,\"totalQuantity\":null,\"paid\":null}");

        verify(orderService).applyDeliveryState(10L, state);
        verifyNoInteractions(outboxEventRepository);
    }

    @Test
    @DisplayName("Outbox가 만든 JSON을 JsonSerializer가 한 번 더 감싼 배송 이벤트도 해석한다")
    void handleDeliveryStatusEvent_doubleEncoded() throws Exception {
        orderEventHandler.handleDeliveryStatusEvent(
                objectMapper.writeValueAsString("{\"orderId\":10,\"userId\":1,\"orderState\":\"SHIPPING\"}"));

        verify(orderService).applyDeliveryState(10L, OrderState.SHIPPING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"주문 완료", "배송중", "배송 완료", "구매 확정", "주문 취소", "CANCELED", "READY_FOR_SHIPMENT"})
    @DisplayName("주문 서비스가 직접 발행한 이벤트와 나머지 배송 상태는 무시한다")
    void handleDeliveryStatusEvent_ignoresOthers(String state) {
        orderEventHandler.handleDeliveryStatusEvent("{\"orderId\":10,\"userId\":1,\"orderState\":\"" + state + "\"}");

        verifyNoInteractions(orderService, outboxEventRepository);
    }

    @Test
    @DisplayName("배송 상태 이벤트를 처리하지 못하면 예외를 던져 재시도되게 한다")
    void handleDeliveryStatusEvent_failure_isRethrown() {
        doThrow(new OrderException(OrderErrorCode.ORDER_NOT_FOUND)).when(orderService).applyDeliveryState(any(), any());

        assertThatThrownBy(() -> orderEventHandler.handleDeliveryStatusEvent("{\"orderId\":10,\"orderState\":\"SHIPPING\"}"))
                .isInstanceOf(OrderException.class);
        assertThatThrownBy(() -> orderEventHandler.handleDeliveryStatusEvent("{not-valid-json"))
                .isInstanceOf(OrderException.class);
    }

    @Test
    @DisplayName("이미 취소된 주문이 결제되면 되살리지 않고 환불한다")
    void handlePaymentCompleteEvent_canceledOrder_isRefunded() {
        Order order = mock(Order.class);
        when(order.getState()).thenReturn(OrderState.CANCELED);
        when(orderService.lockOrder(10L)).thenReturn(order);

        orderEventHandler.handlePaymentCompleteEvent("{\"orderId\":10,\"paymentId\":77,\"userId\":1,\"success\":true}");

        verify(orderService).refundPayment(10L);
        verify(order, never()).complete();
        verifyNoInteractions(outboxEventRepository);
    }
}
