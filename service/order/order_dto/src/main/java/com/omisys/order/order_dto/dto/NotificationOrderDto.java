package com.omisys.order.order_dto.dto;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class NotificationOrderDto {

    private long orderId;
    private Long userId;
    private String orderState;
    private String displayProductName;
    private Integer totalQuantity;
    /** 주문 취소 이벤트에서만 채운다. false면 결제된 적이 없어 배송이 생길 수 없는 주문이다. */
    private Boolean paid;

    public NotificationOrderDto(long orderId, Long userId, String orderState,
                                String displayProductName, Integer totalQuantity) {
        this(orderId, userId, orderState, displayProductName, totalQuantity, null);
    }

}
