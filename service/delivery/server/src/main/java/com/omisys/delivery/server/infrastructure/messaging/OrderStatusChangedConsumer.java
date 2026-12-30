package com.omisys.delivery.server.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.delivery.server.application.service.DeliveryService;
import com.omisys.delivery.server.exception.DeliveryErrorCode;
import com.omisys.delivery.server.exception.DeliveryException;
import com.omisys.order.order_dto.dto.NotificationOrderDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j(topic = "OrderStatusChangedConsumer")
public class OrderStatusChangedConsumer {

    // order는 상태를 한글 설명으로, delivery는 enum 이름(CANCELED)으로 보낸다. 자기 이벤트는 걸러야 한다
    private static final String ORDER_CANCELED = "주문 취소";

    private final DeliveryService deliveryService;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = KafkaTopicConstant.ORDER_STATUS_CHANGED, groupId = "delivery-order-status-group")
    public void consume(String message) {
        try {
            NotificationOrderDto event = objectMapper.readValue(message, NotificationOrderDto.class);
            if (!ORDER_CANCELED.equals(event.getOrderState())) {
                return;
            }
            log.info("Received order canceled event: orderId={} paid={}", event.getOrderId(), event.getPaid());
            deliveryService.cancelByOrder(event);
        } catch (Exception e) {
            log.error("Failed to process order status changed event: {}", e.getMessage(), e);
            throw new DeliveryException(DeliveryErrorCode.SERVICE_UNAVAILABLE);
        }
    }
}
