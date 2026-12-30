package com.omisys.order.server.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.server.application.service.PreOrderSlotService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/** 재시도를 다 쓴 사전예약의 슬롯을 돌려준다. */
@Service
@RequiredArgsConstructor
@Slf4j(topic = "PreOrderDltConsumer")
public class PreOrderDltConsumer {

    private final PreOrderSlotService preOrderSlotService;
    private final ObjectMapper objectMapper;

    // DLT로 옮겨진 레코드에는 타입 헤더가 없어 기본 JsonDeserializer로는 읽을 수 없다
    @KafkaListener(topics = KafkaTopicConstant.PROCESS_PREORDER_DLT, groupId = "order-preorder-dlt-group",
            properties = "value.deserializer=org.apache.kafka.common.serialization.StringDeserializer")
    public void consume(String payload) {
        PreOrderMessage message;
        String productId;
        try {
            message = PreOrderMessage.parse(objectMapper, payload);
            productId = message.productId();
        } catch (JsonProcessingException | RuntimeException e) {
            log.error("해석할 수 없는 사전예약 DLT 레코드를 건너뛴다. payload={}", payload, e);
            return;
        }
        if (message.reservation() == null) {
            log.error("예약 번호가 없는 이전 버전 메시지라 슬롯을 자동으로 돌려줄 수 없다. payload={}", payload);
            return;
        }
        preOrderSlotService.releaseFailedReservation(message.reservation(), productId);
    }
}
