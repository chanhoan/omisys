package com.omisys.order.server.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.NotificationOrderDto;
import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.OrderProductInfo;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.order.server.OrderApplication;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.OrderProduct;
import com.omisys.order.server.domain.model.PreOrderReservation;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.domain.repository.OrderProductRepository;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.order.server.domain.repository.PreOrderReservationRepository;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import com.omisys.user_dto.infrastructure.AddressDto;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import com.omisys.user_dto.infrastructure.UserDto;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** 취소·만료·관리자 상태 변경이 결제 결과에 맞게 주문과 원격 자원을 정리하는지 확인한다. */
class OrderCancellationTest {

    private static final long OWNER = 1L;
    private static final long ADMIN = 99L;
    private static final long ORDER_ID = 10L;
    private static final long COUPON_ID = 7L;

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final OrderProductRepository orderProductRepository = mock(OrderProductRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final UserClient userClient = mock(UserClient.class);
    private final PaymentClient paymentClient = mock(PaymentClient.class);
    private final ProductClient productClient = mock(ProductClient.class);
    private final PromotionClient promotionClient = mock(PromotionClient.class);
    private final PreOrderReservationRepository reservationRepository = mock(PreOrderReservationRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OrderService orderService = new OrderService(objectMapper, orderRepository, userClient,
            paymentClient, productClient, promotionClient, orderProductRepository, outboxRepository,
            mock(OrderCreateService.class),
            new PreOrderSlotService(orderRepository, reservationRepository, outboxRepository, objectMapper));

    private Order order;

    @BeforeEach
    void setUp() {
        order = order();
        OrderProduct line = OrderProduct.createOrderProduct("p1", BigDecimal.valueOf(5000), "상품", 2, COUPON_ID, order);
        order.addOrderProduct(line);
        when(orderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(order));
        when(orderProductRepository.findByOrder(order)).thenReturn(List.of(line));
        UserDto owner = user(OWNER, UserDto.UserRole.ROLE_USER);
        UserDto admin = user(ADMIN, UserDto.UserRole.ROLE_ADMIN);
        when(userClient.getUser(OWNER)).thenReturn(owner);
        when(userClient.getUser(ADMIN)).thenReturn(admin);
        when(paymentClient.cancelPayment(any())).thenReturn(SettleResult.CANCELED);
    }

    @Test
    void outboxPollerIsScheduled() {
        assertThat(OrderApplication.class).hasAnnotation(EnableScheduling.class);
    }

    // ── cancelOrder ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("취소: 결제 환불 → 포인트 → 재고 → 쿠폰 순서로 정리하고 취소 이벤트를 저장한다")
    void cancel_completed_settlesInOrder() throws Exception {
        order.complete();

        orderService.cancelOrder(OWNER, ORDER_ID);

        InOrder calls = inOrder(paymentClient, userClient, productClient, promotionClient, outboxRepository);
        calls.verify(paymentClient).cancelPayment(any());
        calls.verify(userClient).createPointHistory(any());
        ArgumentCaptor<StockDto.Rollback> stock = ArgumentCaptor.forClass(StockDto.Rollback.class);
        calls.verify(productClient).rollbackStock(stock.capture());
        calls.verify(promotionClient).refundCoupon(COUPON_ID, OWNER);
        calls.verify(outboxRepository).save(any());

        assertThat(stock.getValue().getOrderNo()).isEqualTo(order.getOrderNo());
        assertThat(stock.getValue().getProductQuantities()).isEqualTo(Map.of("p1", 2));
        assertThat(stock.getValue().isOrderCommitted()).isTrue();
        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
        assertCanceledEvent(true);
    }

    @ParameterizedTest
    @EnumSource(value = SettleResult.class, names = {"UNPAID", "NOT_FOUND"})
    @DisplayName("취소: 미결제 주문도 결제를 먼저 닫아야 취소되고, 결제된 적 없음을 이벤트에 남긴다")
    void cancel_pending_closesPayment(SettleResult result) throws Exception {
        when(paymentClient.cancelPayment(any())).thenReturn(result);

        orderService.cancelOrder(OWNER, ORDER_ID);

        verify(paymentClient).cancelPayment(any());
        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
        assertCanceledEvent(false);
    }

    @ParameterizedTest
    @EnumSource(value = OrderState.class, names = {"PENDING_PAYMENT", "COMPLETED"})
    @DisplayName("취소: 결제 정리가 실패하면 포인트·재고·쿠폰·주문을 건드리지 않는다")
    void cancel_paymentFails_changesNothing(OrderState state) {
        order.updateState(state);
        when(paymentClient.cancelPayment(any())).thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> orderService.cancelOrder(OWNER, ORDER_ID)).isInstanceOf(OrderException.class);

        assertUntouched(state);
    }

    @Test
    @DisplayName("취소: 결과 본문이 없는 이전 버전 payment의 응답은 환불 성공으로 보지 않는다")
    void cancel_oldPaymentResponse_isFailure() {
        order.complete();
        when(paymentClient.cancelPayment(any())).thenReturn(null);

        assertThatThrownBy(() -> orderService.cancelOrder(OWNER, ORDER_ID)).isInstanceOf(OrderException.class);

        assertUntouched(OrderState.COMPLETED);
    }

    @Test
    @DisplayName("취소: 결제 완료된 주문인데 결제 정보가 없으면 환불을 확인할 수 없어 거절한다")
    void cancel_completedWithoutPayment_isRejected() {
        order.complete();
        when(paymentClient.cancelPayment(any())).thenReturn(SettleResult.NOT_FOUND);

        assertThatThrownBy(() -> orderService.cancelOrder(OWNER, ORDER_ID))
                .isInstanceOfSatisfying(OrderException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_PAYMENT_NOT_FOUND));

        assertUntouched(OrderState.COMPLETED);
    }

    @Test
    @DisplayName("취소: 0원 주문은 결제 서비스를 부르지 않고 포인트·재고·쿠폰을 돌려준다")
    void cancel_free_skipsPayment() throws Exception {
        ReflectionTestUtils.setField(order, "totalRealAmount", BigDecimal.ZERO);
        order.complete();

        orderService.cancelOrder(OWNER, ORDER_ID);

        verifyNoInteractions(paymentClient);
        ArgumentCaptor<PointHistoryDto> point = ArgumentCaptor.forClass(PointHistoryDto.class);
        verify(userClient).createPointHistory(point.capture());
        assertThat(point.getValue().getPoint()).isEqualByComparingTo("300");
        verify(productClient).rollbackStock(any());
        verify(promotionClient).refundCoupon(COUPON_ID, OWNER);
        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
        // false면 배송 서비스가 취소 기록을 남기지 않아, 늦게 온 결제 완료 이벤트가 배송을 만든다
        assertCanceledEvent(true);
    }

    @Test
    @DisplayName("상세 조회: 0원 주문은 결제 정보가 없으므로 결제 서비스를 부르지 않는다")
    void getOrder_free_hasNoPayment() {
        ReflectionTestUtils.setField(order, "totalRealAmount", BigDecimal.ZERO);
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order));

        assertThat(orderService.getOrder(OWNER, ORDER_ID).getPayment()).isNull();

        verifyNoInteractions(paymentClient);
    }

    @Test
    @DisplayName("취소: 두 번째 취소는 거절되고 원격 호출이 없다")
    void cancel_twice_secondHasNoRemoteEffect() {
        orderService.cancelOrder(OWNER, ORDER_ID);
        clearInvocations(paymentClient, productClient, promotionClient, outboxRepository, userClient);

        assertThatThrownBy(() -> orderService.cancelOrder(OWNER, ORDER_ID)).isInstanceOf(OrderException.class);

        verifyNoInteractions(paymentClient, productClient, promotionClient, outboxRepository);
        verify(userClient, never()).createPointHistory(any());
    }

    @Test
    @DisplayName("취소: 재고 복구가 실패하면 취소가 실패해 재시도할 수 있다")
    void cancel_stockFails_isRetryable() {
        order.complete();
        doThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE)).doNothing()
                .when(productClient).rollbackStock(any());

        assertThatThrownBy(() -> orderService.cancelOrder(OWNER, ORDER_ID)).isInstanceOf(OrderException.class);
        assertThat(order.getState()).isEqualTo(OrderState.COMPLETED);
        verifyNoInteractions(outboxRepository);

        orderService.cancelOrder(OWNER, ORDER_ID);
        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
    }

    @Test
    @DisplayName("관리자가 취소해도 포인트·쿠폰·알림은 주문자에게 간다")
    void cancel_byAdmin_refundsOwner() throws Exception {
        order.complete();

        orderService.cancelOrder(ADMIN, ORDER_ID);

        ArgumentCaptor<PointHistoryDto> point = ArgumentCaptor.forClass(PointHistoryDto.class);
        verify(userClient).createPointHistory(point.capture());
        assertThat(point.getValue().getUserId()).isEqualTo(OWNER);
        verify(promotionClient).refundCoupon(COUPON_ID, OWNER);
        assertCanceledEvent(true);
    }

    @Test
    @DisplayName("포인트를 쓰지 않은 주문은 0원 환불 내역을 만들지 않는다")
    void cancel_withoutPoint_skipsPointRefund() {
        ReflectionTestUtils.setField(order, "pointPrice", BigDecimal.ZERO);

        orderService.cancelOrder(OWNER, ORDER_ID);

        verify(userClient, never()).createPointHistory(any());
    }

    // ── 관리자 상태 변경 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("관리자 상태 변경: 취소된 주문은 되살릴 수 없다")
    void updateState_canceledOrder_isRejected() {
        order.cancel();

        assertThatThrownBy(() -> orderService.updateOrderState(ADMIN, ORDER_ID, "COMPLETED"))
                .isInstanceOf(OrderException.class);
        assertThatThrownBy(() -> orderService.registerOrderInvoiceNumber(ADMIN, ORDER_ID, "INV"))
                .isInstanceOf(OrderException.class);

        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
        verifyNoInteractions(outboxRepository);
    }

    @Test
    @DisplayName("관리자 상태 변경: CANCELED는 환불을 포함한 취소로 처리한다")
    void updateState_toCanceled_refunds() throws Exception {
        order.complete();

        orderService.updateOrderState(ADMIN, ORDER_ID, "CANCELED");

        verify(paymentClient).cancelPayment(any());
        verify(productClient).rollbackStock(any());
        assertCanceledEvent(true);
    }

    // ── expireUnpaidOrder ───────────────────────────────────────────────────────

    @ParameterizedTest
    @EnumSource(value = SettleResult.class, names = {"UNPAID", "NOT_FOUND"})
    @DisplayName("만료: 미결제가 확정되거나 결제 행이 없으면 자원을 돌려주고 취소한다")
    void expire_unpaid_cancels(SettleResult result) throws Exception {
        when(paymentClient.expirePayment(ORDER_ID)).thenReturn(result);

        orderService.expireUnpaidOrder(ORDER_ID);

        verify(userClient).createPointHistory(any());
        verify(productClient).rollbackStock(any());
        verify(promotionClient).refundCoupon(COUPON_ID, OWNER);
        verify(paymentClient, never()).cancelPayment(any());
        assertThat(order.getState()).isEqualTo(OrderState.CANCELED);
        assertCanceledEvent(false);
    }

    @Test
    @DisplayName("만료: 결제된 주문은 취소하지 않고 결제 완료 이벤트에 맡긴다")
    void expire_paid_isLeftAlone() {
        when(paymentClient.expirePayment(ORDER_ID)).thenReturn(SettleResult.PAID);

        orderService.expireUnpaidOrder(ORDER_ID);

        verify(paymentClient).expirePayment(ORDER_ID);
        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("만료: 결제 상태를 확인하지 못하면 아무것도 바꾸지 않고 실패한다")
    void expire_paymentCallFails_changesNothing() {
        when(paymentClient.expirePayment(ORDER_ID)).thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> orderService.expireUnpaidOrder(ORDER_ID)).isInstanceOf(OrderException.class);

        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    @ParameterizedTest
    @NullSource
    @DisplayName("만료: 결과를 해석할 수 없는 응답도 미결제로 보지 않는다")
    void expire_emptyResult_changesNothing(SettleResult result) {
        when(paymentClient.expirePayment(ORDER_ID)).thenReturn(result);

        assertThatThrownBy(() -> orderService.expireUnpaidOrder(ORDER_ID)).isInstanceOf(OrderException.class);

        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    @ParameterizedTest
    @EnumSource(value = OrderState.class, names = "PENDING_PAYMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("만료: 잠근 뒤 결제 대기가 아니면 결제 서비스를 호출하지 않는다")
    void expire_notPending_isSkipped(OrderState state) {
        order.updateState(state);

        orderService.expireUnpaidOrder(ORDER_ID);

        verify(orderRepository).findByIdForUpdate(ORDER_ID);
        verifyNoInteractions(paymentClient);
        assertUntouched(state);
    }

    // ── 사전예약 슬롯 ──────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "admin", "expire"})
    @DisplayName("사전예약 주문이 취소·만료되면 슬롯 반환 이벤트를 한 번 저장한다")
    void preOrder_canceled_releasesSlot(String how) throws Exception {
        ReflectionTestUtils.setField(order, "type", OrderType.PREORDER);
        when(reservationRepository.findByOrderId(ORDER_ID))
                .thenReturn(Optional.of(new PreOrderReservation("r-1", 5L, OWNER)));
        when(paymentClient.expirePayment(ORDER_ID)).thenReturn(SettleResult.UNPAID);

        switch (how) {
            case "cancel" -> orderService.cancelOrder(OWNER, ORDER_ID);
            case "admin" -> orderService.updateOrderState(ADMIN, ORDER_ID, "CANCELED");
            default -> orderService.expireUnpaidOrder(ORDER_ID);
        }
        orderService.expireUnpaidOrder(ORDER_ID);

        ArgumentCaptor<OutboxEvent> events = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository, times(2)).save(events.capture());
        OutboxEvent release = events.getAllValues().stream()
                .filter(e -> e.getEventType().equals(KafkaTopicConstant.ERROR_IN_PROCESS_PREORDER))
                .findFirst().orElseThrow();
        assertThat(release.getMessageKey()).isEqualTo(String.valueOf(OWNER));
        assertThat(objectMapper.readValue(release.getPayload(), PreOrderReservationDto.class))
                .isEqualTo(new PreOrderReservationDto("r-1", 5L, OWNER));
    }

    // ── refundPayment (취소된 주문에 늦게 도착한 결제) ─────────────────────────────────

    @Test
    @DisplayName("환불: 결제 환불만 요청하고 결과가 불확실하면 실패해 이벤트가 재시도되게 한다")
    void refundPayment_requiresDefiniteResult() {
        orderService.refundPayment(ORDER_ID);
        verify(paymentClient).cancelPayment(any());

        when(paymentClient.cancelPayment(any())).thenReturn(null);
        assertThatThrownBy(() -> orderService.refundPayment(ORDER_ID)).isInstanceOf(OrderException.class);
        verifyNoInteractions(productClient, promotionClient);
    }

    // ── 배송 상태 반영 ─────────────────────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource({
            "COMPLETED, SHIPPING, SHIPPING",
            "READY_FOR_SHIPMENT, SHIPPING, SHIPPING",
            "COMPLETED, DELIVERED, DELIVERED",
            "SHIPPING, DELIVERED, DELIVERED",
            "SHIPPING, SHIPPING, SHIPPING",
            "DELIVERED, SHIPPING, DELIVERED",
            "DELIVERED, DELIVERED, DELIVERED",
            "PURCHASE_CONFIRMED, DELIVERED, PURCHASE_CONFIRMED",
            "CANCELED, SHIPPING, CANCELED",
            "CANCELED, DELIVERED, CANCELED"
    })
    @DisplayName("배송 상태: 앞으로만 진행하고, 중복·역순·취소·확정된 주문은 그대로 두며 이벤트를 다시 내지 않는다")
    void deliveryState_onlyMovesForward(OrderState before, OrderState event, OrderState after) {
        order.updateState(before);

        orderService.applyDeliveryState(ORDER_ID, event);

        assertUntouched(after);
        verify(orderRepository).findByIdForUpdate(ORDER_ID);
    }

    @Test
    @DisplayName("배송 상태: 결제 완료 반영이 늦은 주문은 실패시켜 재시도되게 한다")
    void deliveryState_beforePaymentApplied_isRetried() {
        assertThatThrownBy(() -> orderService.applyDeliveryState(ORDER_ID, OrderState.SHIPPING))
                .isInstanceOf(OrderException.class);

        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("배송 상태: 삭제된 주문의 이벤트는 무시한다")
    void deliveryState_deletedOrder_isIgnored() {
        when(orderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.empty());

        assertThatCode(() -> orderService.applyDeliveryState(ORDER_ID, OrderState.DELIVERED)).doesNotThrowAnyException();
    }

    // ── 결제창 다시 열기 ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("결제창: 저장된 주문 금액으로 요청해 주소를 돌려주고 주문은 바꾸지 않는다")
    void checkout_pending_returnsUrl() {
        when(paymentClient.checkout(any())).thenReturn(new PaymentInternalDto.Checkout(true, "https://toss/1"));

        OrderCreateResponse response = orderService.checkout(OWNER, ORDER_ID);

        assertThat(response.orderId()).isEqualTo(ORDER_ID);
        assertThat(response.checkoutUrl()).isEqualTo("https://toss/1");
        assertThat(response.paid()).isFalse();
        ArgumentCaptor<PaymentInternalDto.Create> request = ArgumentCaptor.forClass(PaymentInternalDto.Create.class);
        verify(paymentClient).checkout(request.capture());
        assertThat(request.getValue().getOrderId()).isEqualTo(ORDER_ID);
        assertThat(request.getValue().getUserId()).isEqualTo(OWNER);
        assertThat(request.getValue().getOrderName()).isEqualTo(order.getOrderNo());
        assertThat(request.getValue().getAmount()).isEqualTo(order.getTotalRealAmount().longValue());
        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("결제창: 관리자라도 주문자가 아니면 403, 없는 주문은 404")
    void checkout_notOwnerOrMissing() {
        assertError(() -> orderService.checkout(ADMIN, ORDER_ID), OrderErrorCode.ORDER_PERMISSION_DENIED);

        when(orderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.empty());
        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.ORDER_NOT_FOUND);
        verifyNoInteractions(paymentClient);
    }

    @ParameterizedTest
    @EnumSource(value = OrderState.class, names = "PENDING_PAYMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("결제창: 결제 대기가 아니면 결제 서비스를 부르지 않고 409")
    void checkout_notPending(OrderState state) {
        order.updateState(state);

        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT);
        verifyNoInteractions(paymentClient);
    }

    @Test
    @DisplayName("결제창: 결제 서비스가 이미 결제됐다고 하면 409, 답이 없거나 실패하면 503")
    void checkout_notPayableOrUnavailable() {
        when(paymentClient.checkout(any())).thenReturn(new PaymentInternalDto.Checkout(false, null));
        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT);

        when(paymentClient.checkout(any())).thenReturn(null, new PaymentInternalDto.Checkout(true, " "));
        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.SERVICE_UNAVAILABLE);
        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.SERVICE_UNAVAILABLE);

        when(paymentClient.checkout(any())).thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));
        assertError(() -> orderService.checkout(OWNER, ORDER_ID), OrderErrorCode.SERVICE_UNAVAILABLE);
        assertUntouched(OrderState.PENDING_PAYMENT);
    }

    // ── 구매 확정 ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("구매 확정: 배송 완료된 내 주문을 확정하면 리뷰 작성 조건을 만족한다")
    void confirmPurchase_delivered() throws Exception {
        order.updateState(OrderState.DELIVERED);
        when(orderRepository.findById(ORDER_ID)).thenReturn(Optional.of(order));
        assertThat(orderService.isPurchaseConfirmed(ORDER_ID, OWNER)).isFalse();

        assertThat(orderService.confirmPurchase(OWNER, ORDER_ID)).isEqualTo(ORDER_ID);

        assertThat(orderService.isPurchaseConfirmed(ORDER_ID, OWNER)).isTrue();
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository).save(event.capture());
        assertThat(objectMapper.readValue(event.getValue().getPayload(), NotificationOrderDto.class).getOrderState())
                .isEqualTo("구매 확정");
    }

    @Test
    @DisplayName("구매 확정: 관리자라도 주문자가 아니면 403, 없는 주문은 404")
    void confirmPurchase_notOwnerOrMissing() {
        order.updateState(OrderState.DELIVERED);

        assertError(() -> orderService.confirmPurchase(ADMIN, ORDER_ID), OrderErrorCode.ORDER_PERMISSION_DENIED);
        assertUntouched(OrderState.DELIVERED);

        when(orderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.empty());
        assertError(() -> orderService.confirmPurchase(OWNER, ORDER_ID), OrderErrorCode.ORDER_NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(value = OrderState.class, names = "DELIVERED", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("구매 확정: 배송 완료가 아니면 이미 확정된 주문까지 409")
    void confirmPurchase_notDelivered(OrderState state) {
        order.updateState(state);

        assertError(() -> orderService.confirmPurchase(OWNER, ORDER_ID), OrderErrorCode.ORDER_NOT_DELIVERED);
        assertUntouched(state);
    }

    private static void assertError(ThrowingCallable call, OrderErrorCode expected) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OrderException.class, e ->
                assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    private void assertUntouched(OrderState state) {
        assertThat(order.getState()).isEqualTo(state);
        verify(userClient, never()).createPointHistory(any());
        verifyNoInteractions(productClient, promotionClient, outboxRepository);
    }

    private void assertCanceledEvent(boolean paid) throws Exception {
        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(KafkaTopicConstant.ORDER_STATUS_CHANGED);
        assertThat(captor.getValue().getMessageKey()).isEqualTo(String.valueOf(OWNER));
        NotificationOrderDto dto = objectMapper.readValue(captor.getValue().getPayload(), NotificationOrderDto.class);
        assertThat(dto.getOrderState()).isEqualTo("주문 취소");
        assertThat(dto.getUserId()).isEqualTo(OWNER);
        assertThat(dto.getPaid()).isEqualTo(paid);
    }

    private static Order order() {
        UUID productId = UUID.randomUUID();
        ProductDto product = ProductDto.builder().productId(productId)
                .discountedPrice(BigDecimal.valueOf(5000)).build();
        Order order = Order.createOrder(OWNER, "S20260101000000123456", new OrderCreateRequest("STANDARD",
                        List.of(new OrderProductInfo(productId.toString(), 2, COUPON_ID)), BigDecimal.valueOf(300), 1L),
                List.of(product), BigDecimal.ZERO, mock(AddressDto.class));
        ReflectionTestUtils.setField(order, "orderId", ORDER_ID);
        return order;
    }

    private static UserDto user(long id, UserDto.UserRole role) {
        UserDto user = mock(UserDto.class);
        when(user.getUserId()).thenReturn(id);
        when(user.getRole()).thenReturn(role.name());
        return user;
    }
}
