package com.omisys.order.server.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;

/** 사전예약 주문 요청. 이전 버전 product가 보낸 메시지에는 예약 정보가 없어 reservation이 null이다. */
record PreOrderMessage(OrderCreateRequest order, PreOrderReservationDto reservation) {

    static PreOrderMessage parse(ObjectMapper objectMapper, String payload) throws JsonProcessingException {
        // DLT 레코드는 order의 프로듀서 직렬화 설정에 따라 JSON 문자열로 한 번 더 감싸여 있을 수 있다
        JsonNode body = objectMapper.readTree(payload);
        String json = body.isTextual() ? body.textValue() : payload;
        OrderCreateRequest order = objectMapper.readValue(json, OrderCreateRequest.class);
        PreOrderReservationDto reservation = objectMapper.readValue(json, PreOrderReservationDto.class);
        return new PreOrderMessage(order, reservation.hasAllIds() ? reservation : null);
    }

    String productId() {
        return order.getOrderProductInfos().get(0).getProductId();
    }
}
