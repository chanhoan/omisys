package com.omisys.product.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.product.application.preorder.PreOrderLockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** 주문이 실패·만료·취소된 사전예약의 슬롯을 돌려준다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class PreOrderReleaseConsumer {

    private final PreOrderLockService preOrderLockService;
    private final ObjectMapper objectMapper;

    // order는 타입 헤더 없는 JSON 문자열을 보내 기본 JsonDeserializer로는 읽을 수 없다.
    // 이 그룹이 처음 붙기 전에 발행된 반환도 놓치지 않도록 처음부터 읽는다
    @KafkaListener(topics = KafkaTopicConstant.ERROR_IN_PROCESS_PREORDER, groupId = "product-preorder-release-group",
            properties = {"value.deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                    "auto.offset.reset=earliest"})
    public void consume(String payload) {
        PreOrderReservationDto reservation;
        try {
            // order의 프로듀서 직렬화 설정에 따라 JSON 문자열로 한 번 더 감싸여 올 수 있다
            JsonNode body = objectMapper.readTree(payload);
            reservation = objectMapper.readValue(
                    body.isTextual() ? body.textValue() : payload, PreOrderReservationDto.class);
        } catch (JsonProcessingException e) {
            log.error("해석할 수 없는 사전예약 슬롯 반환 이벤트를 건너뛴다. payload={}", payload, e);
            return;
        }
        if (reservation == null || !reservation.hasAllIds()) {
            log.error("예약 정보가 빠진 사전예약 슬롯 반환 이벤트를 건너뛴다. payload={}", payload);
            return;
        }
        preOrderLockService.release(reservation);
        log.info("사전예약 슬롯 반환: {}", reservation);
    }
}
