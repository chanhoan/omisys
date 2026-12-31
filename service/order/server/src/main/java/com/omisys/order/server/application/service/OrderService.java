package com.omisys.order.server.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.NotificationOrderDto;
import com.omisys.order.server.application.service.mapper.OrderMapper;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.OrderProduct;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.repository.OrderProductRepository;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import com.omisys.order.server.presentation.response.OrderResponse;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.Cancel;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.omisys.product.product_dto.StockDto;
import com.omisys.user_dto.infrastructure.AddressDto;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import com.omisys.user_dto.infrastructure.UserDto;
import com.omisys.user_dto.infrastructure.UserDto.UserRole;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j(topic = "OrderService")
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class OrderService {

    private static final Set<OrderState> NOTIFIABLE_STATES = EnumSet.of(
            OrderState.COMPLETED, OrderState.SHIPPING, OrderState.DELIVERED,
            OrderState.PURCHASE_CONFIRMED, OrderState.CANCELED);

    private final ObjectMapper objectMapper;
    private final OrderRepository orderRepository;
    private final UserClient userClient;
    private final PaymentClient paymentClient;
    private final ProductClient productClient;
    private final PromotionClient promotionClient;
    private final OrderProductRepository orderProductRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final OrderCreateService orderCreateService;
    private final PreOrderSlotService preOrderSlotService;
    private static final String POINT_HISTORY_TYPE_REFUND = "환불";
    private static final String POINT_DESCRIPTION_ORDER_CANCEL = "주문 취소";
    private static final String CANCEL_REASON = "단순 변심";

    @Transactional
    public Long cancelOrder(Long userId, Long orderId) {
        return cancelOrder(userClient.getUser(userId), orderId);
    }

    // 환불이 확정된 뒤에만 나머지를 되돌린다. 중간에 실패하면 주문 상태가 그대로 남아 다시 취소할 수 있고,
    // 결제·포인트·재고·쿠폰 쪽은 같은 주문의 반복 요청을 한 번만 적용한다
    private Long cancelOrder(UserDto user, Long orderId) {
        Order order = lockOrder(orderId);
        order.validateOrderPermission(user);
        order.validateOrderUpdate();

        // 0원 주문은 결제 정보가 없다. 완료된 주문이므로 CANCELED로 봐야 배송 서비스가 늦은 결제 완료 이벤트를 막는다
        SettleResult result = order.isFree() ? SettleResult.CANCELED : cancelPayment(orderId);
        if (result == SettleResult.NOT_FOUND && order.getState() == OrderState.COMPLETED) {
            throw new OrderException(OrderErrorCode.ORDER_PAYMENT_NOT_FOUND, orderId);
        }
        releaseAndCancel(order, result == SettleResult.CANCELED);
        return orderId;
    }

    /** 취소된 주문이 뒤늦게 결제됐을 때 돈만 돌려준다. */
    public void refundPayment(Long orderId) {
        cancelPayment(orderId);
    }

    /** 결제 기한이 지난 주문을 취소한다. 결제 서비스가 미결제라고 확정한 경우에만 진행한다. */
    @Transactional
    public void expireUnpaidOrder(Long orderId) {
        Order order = lockOrder(orderId);
        if (order.getState() != OrderState.PENDING_PAYMENT) {
            return;
        }

        SettleResult result = paymentClient.expirePayment(orderId);
        if (result == null) {
            throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
        }
        if (result == SettleResult.PAID) {
            log.info("결제된 주문이라 만료하지 않음. 결제 완료 이벤트가 처리한다. orderId={}", orderId);
            return;
        }
        releaseAndCancel(order, result == SettleResult.CANCELED);
    }

    private void releaseAndCancel(Order order, boolean paid) {
        try {
            refundPoint(order);
            rollbackStock(order);
        } catch (RuntimeException e) {
            log.error("[COMPENSATION-FAIL] 결제는 정리됐지만 포인트·재고 복구 실패 — 주문 취소 재시도 필요. orderId={}",
                    order.getOrderId(), e);
            throw e;
        }
        refundCoupons(order);
        order.cancel();
        preOrderSlotService.releaseByCanceledOrder(order);
        saveOutboxEvent(order, order.getUserId(), OrderState.CANCELED, paid);
    }

    @Transactional
    public Long updateOrderState(Long userId, Long orderId, String orderState) {
        UserDto user = userClient.getUser(userId);

        if (user.getRole().equals(UserRole.ROLE_USER.name())) {
            throw new OrderException(OrderErrorCode.ORDER_PERMISSION_DENIED);
        }

        OrderState state;
        try {
            state = OrderState.valueOf(orderState);
        } catch (IllegalArgumentException e) {
            throw new OrderException(OrderErrorCode.ORDER_STATE_NOT_FOUND);
        }

        // 상태만 바꾸면 환불 없이 취소되므로 취소 절차를 그대로 탄다
        if (state == OrderState.CANCELED) {
            return cancelOrder(user, orderId);
        }

        Order order = lockOrder(orderId);
        order.updateState(state);

        if (NOTIFIABLE_STATES.contains(state)) {
            saveOutboxEvent(order, userId, state, null);
        }

        return orderId;
    }

    /** 배송 서비스가 알린 진행 상태를 반영한다. 고객 알림은 배송 이벤트로 이미 나가므로 다시 발행하지 않는다. */
    @Transactional
    public void applyDeliveryState(Long orderId, OrderState deliveryState) {
        // 삭제된 주문은 조회되지 않는다. 구매 확정 뒤에만 지울 수 있어 반영할 것도 없다
        orderRepository.findByIdForUpdate(orderId).ifPresent(order -> order.advanceDelivery(deliveryState));
    }

    /** 결제 대기 주문의 결제창 주소를 다시 준다. 주문 잠금을 쥔 채 요청해 취소·만료와 겹치지 않게 한다. */
    @Transactional
    public OrderCreateResponse checkout(Long userId, Long orderId) {
        Order order = lockOrder(orderId);
        order.validateOwner(userId);
        if (order.getState() != OrderState.PENDING_PAYMENT) {
            throw new OrderException(OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT, orderId);
        }

        // 결제 서비스는 email을 쓰지 않는다
        PaymentInternalDto.Checkout checkout = paymentClient.checkout(new PaymentInternalDto.Create(
                userId, orderId, order.getOrderNo(), null, order.getTotalRealAmount().longValue()));
        if (checkout != null && !checkout.isPayable()) {
            throw new OrderException(OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT, orderId);
        }
        if (checkout == null || checkout.getCheckoutUrl() == null || checkout.getCheckoutUrl().isBlank()) {
            throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
        }
        return OrderCreateResponse.of(orderId, checkout.getCheckoutUrl());
    }

    @Transactional
    public Long confirmPurchase(Long userId, Long orderId) {
        Order order = lockOrder(orderId);
        order.validateOwner(userId);
        order.confirmPurchase();
        saveOutboxEvent(order, userId, OrderState.PURCHASE_CONFIRMED, null);
        return orderId;
    }

    private void saveOutboxEvent(Order order, Long userId, OrderState state, Boolean paid) {
        String displayProductName = order.getOrderProducts().get(0).getProductName();
        NotificationOrderDto dto = new NotificationOrderDto(
                order.getOrderId(), order.getUserId(),
                state.getDescription(), displayProductName, order.getTotalQuantity(), paid);
        String payload;
        try {
            payload = objectMapper.writeValueAsString(dto);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize outbox payload for orderId=" + order.getOrderId(), e);
        }
        OutboxEvent event = OutboxEvent.pending(
                "ORDER", String.valueOf(order.getOrderId()),
                KafkaTopicConstant.ORDER_STATUS_CHANGED,
                String.valueOf(userId),
                payload);
        outboxEventRepository.save(event);
    }

    @Transactional
    public Long updateOrderAddress(Long userId, Long orderId, Long addressId) {
        UserDto user = userClient.getUser(userId);
        Order order = lockOrder(orderId);
        order.validateOrderPermission(user);
        order.validateOrderUpdate();

        AddressDto address = userClient.getAddress(addressId);
        orderCreateService.validateAddress(address, userId);

        order.updateAddress(address);
        return orderId;
    }

    @Transactional
    public Long registerOrderInvoiceNumber(Long userId, Long orderId, String invoiceNumber) {
        UserDto user = userClient.getUser(userId);
        Order order = lockOrder(orderId);
        order.validateOrderPermission(user);

        order.registerOrderInvoiceNumber(invoiceNumber);
        return orderId;
    }

    public OrderResponse.OrderGetResponse getOrder(Long userId, Long orderId) {
        UserDto user = userClient.getUser(userId);
        Order order = validateOrderExists(orderId);
        order.validateOrderPermission(user);

        final List<OrderResponse.OrderProductResponse> orderProductResponses = getOrderProductResponses(order);
        final PaymentInternalDto.Get payment = order.isFree() ? null : paymentClient.getPayment(orderId);

        return OrderResponse.OrderGetResponse.from(order, orderProductResponses, payment);
    }

    public Page<OrderResponse.MyOrderGetResponse> getMyOrder(Pageable pageable, Long userId, String keyword,
                                                             String state) {
        UserDto user = userClient.getUser(userId);
        Page<Order> orders = orderRepository.getMyOrder(pageable, userId, keyword, parseState(state));

        List<OrderResponse.MyOrderGetResponse> responses = new ArrayList<>();
        orders.forEach(
                order -> responses.add(OrderResponse.MyOrderGetResponse.from(order, getMyOrderProductResponses(order))));

        return new PageImpl<>(responses, pageable, orders.getTotalElements());
    }

    public Page<OrderResponse.AllOrderGetResponse> getAllOrder(Pageable pageable, Long userId, Long orderUserId,
                                                               String productId, String state,
                                                               LocalDateTime from, LocalDateTime to) {
        UserDto user = userClient.getUser(userId);

        Page<Order> orders = orderRepository.getAllOrder(
                pageable, orderUserId, productId, parseState(state), from, to);

        List<OrderResponse.AllOrderGetResponse> responses = new ArrayList<>();
        orders.forEach(
                order -> responses.add(OrderResponse.AllOrderGetResponse.from(order)));

        return new PageImpl<>(responses, pageable, orders.getTotalElements());
    }

    private OrderState parseState(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        try {
            return OrderState.valueOf(state);
        } catch (IllegalArgumentException e) {
            throw new OrderException(OrderErrorCode.ORDER_STATE_NOT_FOUND);
        }
    }

    public NotificationOrderDto getNotificationOrder(Long orderId) {
        Order order = validateOrderExists(orderId);
        String displayProductName = order.getOrderProducts().get(0).getProductName();
        return OrderMapper.toNotificationOrderDto(order, displayProductName);
    }

    @Transactional
    public void deleteOrder(Long userId, Long orderId) {
        UserDto user = userClient.getUser(userId);
        Order order = lockOrder(orderId);
        order.validateOrderPermission(user);
        order.validateOrderDelete();
        order.delete();
    }


    public boolean isPurchaseConfirmed(Long orderId, Long userId) {
        return orderRepository.findById(orderId)
                .filter(o -> o.getUserId().equals(userId))
                .filter(o -> o.getState().equals(OrderState.PURCHASE_CONFIRMED))
                .isPresent();
    }

    /** 상태를 바꾸기 전에 호출한다. 이후 상태 검사는 잠금을 얻은 시점의 최신 값으로 이뤄진다. */
    @Transactional
    public Order lockOrder(Long orderId) {
        return orderRepository.findByIdForUpdate(orderId).orElseThrow(
                () -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND)
        );
    }

    public Order validateOrderExists(Long orderId) {
        return orderRepository.findById(orderId).orElseThrow(
                () -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND)
        );
    }

    private List<OrderResponse.OrderProductResponse> getOrderProductResponses(Order order) {
        final List<OrderProduct> orderProducts = order.getOrderProducts();
        return orderProducts.stream().map(OrderResponse.OrderProductResponse::fromEntity).toList();
    }

    private List<OrderResponse.MyOrderProductResponse> getMyOrderProductResponses(Order order) {
        final List<OrderProduct> orderProducts = order.getOrderProducts();
        return orderProducts.stream().map(OrderResponse.MyOrderProductResponse::fromEntity).toList();
    }

    private void refundPoint(Order order) {
        if (order.getPointPrice().signum() <= 0) {
            return;
        }
        PointHistoryDto pointHistory = new PointHistoryDto(order.getUserId(), order.getOrderId(), order.getPointPrice()
                , POINT_HISTORY_TYPE_REFUND, POINT_DESCRIPTION_ORDER_CANCEL);
        userClient.createPointHistory(pointHistory);
    }

    private void rollbackStock(Order order) {
        List<OrderProduct> orderProducts = orderProductRepository.findByOrder(order);
        Map<String, Integer> orderProductQuantities = orderProducts.stream().collect(Collectors.toMap(
                OrderProduct::getProductId, OrderProduct::getQuantity));

        productClient.rollbackStock(new StockDto.Rollback(order.getOrderNo(), orderProductQuantities, true));
    }

    private SettleResult cancelPayment(Long orderId) {
        PaymentInternalDto.Cancel paymentCancel = new Cancel(orderId, CANCEL_REASON);
        SettleResult result = paymentClient.cancelPayment(paymentCancel);
        // 이전 버전 payment는 환불에 실패해도 200을 주므로, 결과가 없는 응답은 성공으로 보지 않는다
        if (result == null) {
            throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
        }
        return result;
    }

    private void refundCoupons(Order order) {
        List<OrderProduct> orderProducts = orderProductRepository.findByOrder(order);
        orderProducts.stream()
                .filter(op -> op.getUserCouponId() != null)
                .forEach(op -> {
                    try {
                        promotionClient.refundCoupon(op.getUserCouponId(), order.getUserId());
                    } catch (Exception e) {
                        log.error("[COMPENSATION-FAIL] 쿠폰 환불 실패 — 수동 복구 필요. couponId={}, userId={}", op.getUserCouponId(), order.getUserId(), e);
                    }
                });
    }


}