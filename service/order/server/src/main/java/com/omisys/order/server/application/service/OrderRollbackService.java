package com.omisys.order.server.application.service;

import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.product.product_dto.StockDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
@Slf4j(topic = "OrderRollbackService")
@RequiredArgsConstructor
public class OrderRollbackService {

    private static final String CANCEL_REASON = "주문 생성 실패";

    private final UserClient userClient;
    private final ProductClient productClient;
    private final PromotionClient promotionClient;
    private final PaymentClient paymentClient;

    public void rollbackTransaction(
            Long userId,
            String orderNo,
            Map<String, Integer> deductedProductsQuantities,
            List<Long> usedCoupons,
            Long pointHistoryId,
            Long paymentOrderId) {

        // 존재하지 않게 될 주문의 결제창이 열려 있지 않도록 가장 먼저 닫는다
        if (paymentOrderId != null) {
            try {
                paymentClient.cancelPayment(new PaymentInternalDto.Cancel(paymentOrderId, CANCEL_REASON));
            } catch (Exception e) {
                log.error("[COMPENSATION-FAIL] 결제 세션 취소 실패 — 수동 확인 필요. orderId={}", paymentOrderId, e);
            }
        }

        if (deductedProductsQuantities != null && !deductedProductsQuantities.isEmpty()) {
            try {
                productClient.rollbackStock(
                        new StockDto.Rollback(orderNo, deductedProductsQuantities, false));
            } catch (Exception e) {
                log.error("[COMPENSATION-FAIL] 재고 롤백 실패 — 수동 복구 필요. orderNo={}, quantities={}",
                        orderNo, deductedProductsQuantities, e);
            }
        }

        if (usedCoupons != null && !usedCoupons.isEmpty()) {
            usedCoupons.forEach(couponId -> {
                try {
                    promotionClient.refundCoupon(couponId, userId);
                } catch (Exception e) {
                    log.error("[COMPENSATION-FAIL] 쿠폰 롤백 실패 — 수동 복구 필요. couponId={}, userId={}", couponId, userId, e);
                }
            });
        }

        if (pointHistoryId != null) {
            try {
                userClient.rollbackPoint(pointHistoryId);
            } catch (Exception e) {
                log.error("[COMPENSATION-FAIL] 포인트 롤백 실패 — 수동 복구 필요. pointHistoryId={}", pointHistoryId, e);
            }
        }
    }

}
