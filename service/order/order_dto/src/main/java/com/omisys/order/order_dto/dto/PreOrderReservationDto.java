package com.omisys.order.order_dto.dto;

/**
 * 사전예약 슬롯 하나를 가리킨다. 같은 사용자가 놓았다가 다시 잡은 슬롯은 reservationId가 다르다.
 * 사전예약 주문 요청 payload에 함께 실려 오고, 슬롯을 돌려줄 때 그대로 되돌아간다.
 */
public record PreOrderReservationDto(String reservationId, Long preOrderId, Long userId) {

    public boolean hasAllIds() {
        return reservationId != null && preOrderId != null && userId != null;
    }
}
