package com.omisys.order.server.application.service;

import com.omisys.order.server.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j(topic = "UnpaidOrderExpirationScheduler")
@Component
@RequiredArgsConstructor
public class UnpaidOrderExpirationScheduler {

    private final OrderRepository orderRepository;
    private final OrderService orderService;

    @Value("${order.payment-expiration-minutes:30}")
    private long expirationMinutes;

    @Value("${order.payment-expiration-max-per-run:100}")
    private int maxPerRun;

    // 실행 사이에도 유지해, 앞쪽 주문이 계속 실패해도 상한에 막히지 않고 뒤 주문까지 도달한다
    private long lastOrderId = 0;

    @Scheduled(fixedDelayString = "${order.payment-expiration-interval-ms:60000}")
    public void expireUnpaidOrders() {
        List<Long> orderIds = orderRepository.findUnpaidOrderIds(
                LocalDateTime.now().minusMinutes(expirationMinutes), lastOrderId, PageRequest.of(0, maxPerRun));

        for (Long orderId : orderIds) {
            try {
                orderService.expireUnpaidOrder(orderId);
            } catch (Exception e) {
                log.warn("미결제 주문 만료 실패, 다음 차례에 다시 시도한다. orderId={}", orderId, e);
            }
        }

        lastOrderId = orderIds.size() < maxPerRun ? 0 : orderIds.get(orderIds.size() - 1);
    }
}
