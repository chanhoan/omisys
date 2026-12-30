package com.omisys.order.server.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.NotificationOrderDto;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.event.PaymentCompletedEvent;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j(topic = "OrderEventHandler")
@RequiredArgsConstructor
public class OrderEventHandler {

    private final ObjectMapper objectMapper;
    private final OrderService orderService;
    private final OutboxEventRepository outboxEventRepository;

    @Transactional
    @KafkaListener(topics = KafkaTopicConstant.PAYMENT_COMPLETED, groupId = "order-service-group")
    public void handlePaymentCompleteEvent(String event) {
        try {
            PaymentCompletedEvent paymentCompletedEvent = objectMapper.readValue(event,
                    PaymentCompletedEvent.class);
            Boolean success = paymentCompletedEvent.getSuccess();

            if (success) {
                log.info("===== Payment complete event success =====");
                Order order = orderService.lockOrder(paymentCompletedEvent.getOrderId());
                if (order.getState() == OrderState.CANCELED) {
                    log.warn("취소된 주문이 결제되어 환불한다. orderId={}", paymentCompletedEvent.getOrderId());
                    orderService.refundPayment(paymentCompletedEvent.getOrderId());
                    return;
                }
                if (order.getState() != OrderState.PENDING_PAYMENT) {
                    log.info("이미 처리된 결제 이벤트. orderId={} state={}",
                            paymentCompletedEvent.getOrderId(), order.getState());
                    return;
                }
                order.complete();
                order.setPaymentId(paymentCompletedEvent.getPaymentId());
                saveCompletedOutboxEvent(order, paymentCompletedEvent.getUserId());
            } else {
                log.info("===== Payment complete event fail =====");
                orderService.cancelOrder(paymentCompletedEvent.getUserId(),
                        paymentCompletedEvent.getOrderId());
            }
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            throw new OrderException(OrderErrorCode.EVENT_PROCESSING_FAILED);
        }
    }

    /** 같은 토픽에 주문 서비스가 직접 발행한 이벤트는 상태가 한글 설명이라 여기서 걸러진다. */
    // 주문 이벤트는 타입 헤더 없는 JSON, 배송 이벤트는 JSON 문자열로 한 번 더 감싼 값이라 원문으로 받아 직접 푼다
    @KafkaListener(topics = KafkaTopicConstant.ORDER_STATUS_CHANGED, groupId = "order-delivery-status-group",
            properties = "value.deserializer=org.apache.kafka.common.serialization.StringDeserializer")
    public void handleDeliveryStatusEvent(String event) {
        try {
            JsonNode body = objectMapper.readTree(event);
            NotificationOrderDto delivery = objectMapper.readValue(
                    body.isTextual() ? body.textValue() : event, NotificationOrderDto.class);
            if (OrderState.SHIPPING.name().equals(delivery.getOrderState())) {
                orderService.applyDeliveryState(delivery.getOrderId(), OrderState.SHIPPING);
            } else if (OrderState.DELIVERED.name().equals(delivery.getOrderState())) {
                orderService.applyDeliveryState(delivery.getOrderId(), OrderState.DELIVERED);
            }
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            throw new OrderException(OrderErrorCode.EVENT_PROCESSING_FAILED);
        }
    }

    private void saveCompletedOutboxEvent(Order order, Long userId) {
        String displayProductName = order.getOrderProducts().get(0).getProductName();
        NotificationOrderDto dto = new NotificationOrderDto(
                order.getOrderId(), userId,
                OrderState.COMPLETED.getDescription(), displayProductName, order.getTotalQuantity());
        String payload;
        try {
            payload = objectMapper.writeValueAsString(dto);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize outbox payload for orderId=" + order.getOrderId(), e);
        }
        outboxEventRepository.save(OutboxEvent.pending(
                "ORDER", String.valueOf(order.getOrderId()),
                KafkaTopicConstant.ORDER_STATUS_CHANGED,
                String.valueOf(userId),
                payload));
    }

}
