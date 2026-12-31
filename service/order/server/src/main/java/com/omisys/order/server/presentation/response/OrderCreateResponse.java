package com.omisys.order.server.presentation.response;

/** paid가 true면 결제할 금액이 없어 이미 완료된 주문이고 checkoutUrl은 없다. false면 checkoutUrl로 보낸다. */
public record OrderCreateResponse(Long orderId, String checkoutUrl, boolean paid) {

    public static OrderCreateResponse of(Long orderId, String checkoutUrl) {
        return new OrderCreateResponse(orderId, checkoutUrl, false);
    }

    public static OrderCreateResponse completed(Long orderId) {
        return new OrderCreateResponse(orderId, null, true);
    }
}
