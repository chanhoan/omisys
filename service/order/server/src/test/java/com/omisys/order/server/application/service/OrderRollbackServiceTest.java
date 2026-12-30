package com.omisys.order.server.application.service;

import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.product.product_dto.StockDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class OrderRollbackServiceTest {

    private final UserClient userClient = mock(UserClient.class);
    private final ProductClient productClient = mock(ProductClient.class);
    private final PromotionClient promotionClient = mock(PromotionClient.class);
    private final PaymentClient paymentClient = mock(PaymentClient.class);
    private final OrderRollbackService service =
            new OrderRollbackService(userClient, productClient, promotionClient, paymentClient);

    @Test
    @DisplayName("결제 세션을 먼저 닫고, 실패해도 재고·쿠폰·포인트 보상을 이어간다")
    void rollback_cancelsPaymentFirst_andContinuesOnFailure() {
        when(paymentClient.cancelPayment(any())).thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));

        service.rollbackTransaction(1L, "S1", Map.of("p1", 2), List.of(7L), 9L, 10L);

        InOrder order = inOrder(paymentClient, productClient, promotionClient, userClient);
        order.verify(paymentClient).cancelPayment(argThat(c -> c.getOrderId().equals(10L)));
        ArgumentCaptor<StockDto.Rollback> stock = ArgumentCaptor.forClass(StockDto.Rollback.class);
        order.verify(productClient).rollbackStock(stock.capture());
        order.verify(promotionClient).refundCoupon(7L, 1L);
        order.verify(userClient).rollbackPoint(9L);
        assertThat(stock.getValue().getOrderNo()).isEqualTo("S1");
        assertThat(stock.getValue().isOrderCommitted()).isFalse();
    }

    @Test
    @DisplayName("결제를 요청하지 않았으면 결제 취소도 호출하지 않는다")
    void rollback_withoutPayment_skipsPayment() {
        service.rollbackTransaction(1L, "S1", Map.of("p1", 2), List.of(), null, null);

        verifyNoInteractions(paymentClient);
        verify(productClient).rollbackStock(any());
    }
}
