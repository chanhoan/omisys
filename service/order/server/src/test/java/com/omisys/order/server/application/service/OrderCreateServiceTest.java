
package com.omisys.order.server.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.OrderProductInfo;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import com.omisys.order.server.domain.repository.OrderProductRepository;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import com.omisys.user_dto.infrastructure.AddressDto;
import com.omisys.user_dto.infrastructure.UserDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderCreateServiceTest {

    @Mock private UserClient userClient;
    @Mock private CartService cartService;
    @Mock private OrderProductRepository orderProductRepository;
    @Mock private OrderRepository orderRepository;
    @Mock private ProductClient productClient;
    @Mock private PaymentClient paymentClient;
    @Mock private PromotionClient promotionClient;
    @Mock private OrderRollbackService orderRollbackService;
    @Mock private OutboxEventRepository outboxEventRepository;
    @Spy private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks private OrderCreateService orderCreateService;

    @Test
    @DisplayName("createOrder 성공(STANDARD): 재고차감→주문저장→주문상품저장→장바구니정리→결제생성 흐름이 보장된다")
    void createOrder_success_standard_flow() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 2, null)),
                BigDecimal.ZERO,
                100L
        );

        // ✅ UserDto / AddressDto는 "실객체"로 만들 수 있으면 가장 좋다.
        // 레퍼런스 DTO가 생성자가 막혀있을 수 있어서, 여기서는 mock을 쓰되 "실제로 쓰는 값"만 최소 stubbing 한다.
        UserDto user = mock(UserDto.class);
//        when(user.getPoint()).thenReturn(BigDecimal.ZERO); // 포인트 검증에 사용될 수 있음
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId); // 주소 검증에 사용
        when(userClient.getAddress(100L)).thenReturn(address);

        // ✅ ProductDto는 createOrder 내부 price 계산에서 discountedPrice가 반드시 필요함
        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(5000)); // Order.calculatePrice에서 사용됨
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);

        // save 시 orderId를 강제로 심어준다 (영속화 없이 단위 테스트로 id 흐름 검증)
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 999L);
            return saved;
        });
        when(paymentClient.payment(any(PaymentInternalDto.Create.class)))
                .thenReturn(new PaymentInternalDto.Created("https://checkout.toss/pay/standard"));

        // when
        OrderCreateResponse response = orderCreateService.createOrder(userId, request);

        // then
        assertThat(response.orderId()).isEqualTo(999L);
        assertThat(response.checkoutUrl()).isEqualTo("https://checkout.toss/pay/standard");
        assertThat(response.paid()).isFalse();
        verifyNoInteractions(outboxEventRepository);

        // ✅ 호출 순서(오케스트레이션) 검증
        InOrder inOrder = inOrder(userClient, productClient, orderRepository, orderProductRepository, cartService, paymentClient);

        inOrder.verify(userClient).getUser(userId);
        inOrder.verify(userClient).getAddress(100L);

        inOrder.verify(productClient).getProductList(List.of(productIdStr));
        ArgumentCaptor<StockDto.Reduce> stock = ArgumentCaptor.forClass(StockDto.Reduce.class);
        inOrder.verify(productClient).updateStock(stock.capture());
        assertThat(stock.getValue().getProductQuantities()).isEqualTo(Map.of(productIdStr, 2));

        ArgumentCaptor<Order> savedOrder = ArgumentCaptor.forClass(Order.class);
        inOrder.verify(orderRepository).save(savedOrder.capture());
        assertThat(stock.getValue().getOrderNo()).isNotBlank().isEqualTo(savedOrder.getValue().getOrderNo());
        inOrder.verify(orderProductRepository).save(any());

        inOrder.verify(cartService).orderCartProduct(userId, Map.of(productIdStr, 2));
        inOrder.verify(paymentClient).payment(any(PaymentInternalDto.Create.class));

        verify(orderRollbackService, never()).rollbackTransaction(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("createOrder 성공(PREORDER): cartService.orderCartProduct는 호출되지 않는다")
    void createOrder_success_preorder_no_cart_cleanup() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.PREORDER.name(),
                List.of(new OrderProductInfo(productIdStr, 1, null)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
//        when(user.getPoint()).thenReturn(BigDecimal.ZERO);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(10000));
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 1000L);
            return saved;
        });
        when(paymentClient.payment(any(PaymentInternalDto.Create.class)))
                .thenReturn(new PaymentInternalDto.Created("https://checkout.toss/pay/preorder"));

        // when
        OrderCreateResponse response = orderCreateService.createOrder(userId, request);

        // then
        assertThat(response.orderId()).isEqualTo(1000L);
        assertThat(response.checkoutUrl()).isEqualTo("https://checkout.toss/pay/preorder");

        verify(cartService, never()).orderCartProduct(anyLong(), anyMap());
        verify(paymentClient).payment(any(PaymentInternalDto.Create.class));

        verify(orderRollbackService, never()).rollbackTransaction(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("createOrder 실패: 결제 응답이 null이면 SERVICE_UNAVAILABLE + rollbackTransaction 호출")
    void createOrder_fail_null_payment_response_triggers_rollback() {
        // given
        long userId = 1L;
        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, null)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(10000));
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 1001L);
            return saved;
        });
        when(paymentClient.payment(any(PaymentInternalDto.Create.class))).thenReturn(null);

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> assertThat(((OrderException) ex).getErrorCode())
                        .isEqualTo(OrderErrorCode.SERVICE_UNAVAILABLE));

        verify(orderRollbackService).rollbackTransaction(
                eq(userId), startsWith("S"), eq(Map.of(productIdStr, 1)), eq(List.of()), isNull(), eq(1001L));
    }

    @Test
    @DisplayName("createOrder 실패: 주소 주인이 다르면 ADDRESS_MISMATCH 예외 + 이후 흐름 중단")
    void createOrder_fail_address_mismatch() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, null)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(999L); // mismatch
        when(address.getAddressId()).thenReturn(100L);
        when(userClient.getAddress(100L)).thenReturn(address);

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> {
                    OrderException oe = (OrderException) ex;
                    assertThat(oe.getMessage())
                            .isEqualTo(String.format(OrderErrorCode.ADDRESS_MISMATCH.getMessage(), 100L));
                });

        verify(productClient, never()).getProductList(anyList());
        verify(productClient, never()).updateStock(any());
        verify(orderRepository, never()).save(any());
        verify(paymentClient, never()).payment(any());

        // 현재 구현이 catch에서 rollbackTransaction 호출한다면 여기서 호출되는 것이 정상
        verify(orderRollbackService).rollbackTransaction(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("createOrder 실패: 재고 부족이면 INSUFFICIENT_STOCK 예외 + rollbackTransaction 호출")
    void createOrder_fail_insufficient_stock() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 5, null)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(1); // 부족
//        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(5000));

        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> {
                    OrderException oe = (OrderException) ex;
                    assertThat(oe.getMessage())
                            .isEqualTo(String.format(OrderErrorCode.INSUFFICIENT_STOCK.getMessage(), productId));
                });

        verify(productClient, never()).updateStock(any());
        verify(paymentClient, never()).payment(any());

        verify(orderRollbackService).rollbackTransaction(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("createOrder 실패: 포인트 부족이면 INSUFFICIENT_POINT 예외 + rollbackTransaction 호출")
    void createOrder_fail_insufficient_point() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, null)),
                BigDecimal.valueOf(1000), // 사용 포인트
                100L
        );

        UserDto user = mock(UserDto.class);
        when(user.getPoint()).thenReturn(BigDecimal.valueOf(100)); // 부족
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(10000));
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 888L);
            return saved;
        });

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> {
                    OrderException oe = (OrderException) ex;
                    assertThat(oe.getStatusName()).isEqualTo(OrderErrorCode.INSUFFICIENT_POINT.getStatus().name());
                    assertThat(oe.getMessage()).isEqualTo(OrderErrorCode.INSUFFICIENT_POINT.getMessage());
                });

        verify(paymentClient, never()).payment(any());
        verify(orderRollbackService).rollbackTransaction(eq(userId), any(), anyMap(), anyList(), any(), any());
    }

    @Test
    @DisplayName("createOrder 성공: userCouponId 있는 상품 → promotionClient.applyUserCoupon 호출 후 쿠폰 할인 반영")
    void createOrder_success_with_coupon_applies_discount() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();
        Long userCouponId = 77L;
        BigDecimal couponDiscount = BigDecimal.valueOf(1000);

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, userCouponId)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(5000));
        when(product.getTags()).thenReturn(List.of("COUPON"));
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(promotionClient.applyUserCoupon(userCouponId, userId, BigDecimal.valueOf(5000)))
                .thenReturn(couponDiscount);

        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 777L);
            return saved;
        });
        when(paymentClient.payment(any(PaymentInternalDto.Create.class)))
                .thenReturn(new PaymentInternalDto.Created("https://checkout.toss/pay/coupon"));

        // when
        OrderCreateResponse response = orderCreateService.createOrder(userId, request);

        // then
        assertThat(response.orderId()).isEqualTo(777L);
        assertThat(response.checkoutUrl()).isEqualTo("https://checkout.toss/pay/coupon");
        verify(promotionClient).applyUserCoupon(userCouponId, userId, BigDecimal.valueOf(5000));
        verify(orderRollbackService, never()).rollbackTransaction(eq(userId), any(), anyMap(), anyList(), any(), any());
    }

    @Test
    @DisplayName("createOrder 성공: userCouponId + 수량 2 → promotionClient에 행금액(단가×수량)이 전달된다")
    void createOrder_coupon_applied_with_line_price() {
        // given
        long userId = 1L;
        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();
        Long userCouponId = 77L;

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 2, userCouponId)), // qty=2
                BigDecimal.ZERO, 100L);

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);
        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(5000));
        when(product.getTags()).thenReturn(List.of("COUPON"));
        when(productClient.getProductList(anyList())).thenReturn(List.of(product));

        when(promotionClient.applyUserCoupon(anyLong(), anyLong(), any())).thenReturn(BigDecimal.valueOf(500));
        when(orderRepository.existsByOrderNo(anyString())).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order saved = inv.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 888L);
            return saved;
        });
        when(paymentClient.payment(any(PaymentInternalDto.Create.class)))
                .thenReturn(new PaymentInternalDto.Created("https://checkout.toss/pay/coupon-line"));

        // when
        OrderCreateResponse response = orderCreateService.createOrder(userId, request);

        // then: 행금액 = 5000 × 2 = 10000 이 promotionClient에 전달되어야 한다
        ArgumentCaptor<BigDecimal> priceCaptor = ArgumentCaptor.forClass(BigDecimal.class);
        verify(promotionClient).applyUserCoupon(eq(userCouponId), eq(userId), priceCaptor.capture());
        assertThat(priceCaptor.getValue()).isEqualByComparingTo(BigDecimal.valueOf(10000));
        assertThat(response.checkoutUrl()).isEqualTo("https://checkout.toss/pay/coupon-line");
    }

    @Test
    @DisplayName("createOrder 실패: CB open(CallNotPermittedException) → rollbackTransaction 호출")
    void createOrder_fail_cb_open_triggers_rollback() {
        // given
        long userId = 1L;
        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, null)),
                BigDecimal.ZERO, 100L);

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);
        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        CallNotPermittedException cbException = mock(CallNotPermittedException.class);
        when(productClient.getProductList(anyList())).thenThrow(cbException);

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(CallNotPermittedException.class);

        verify(orderRollbackService).rollbackTransaction(eq(userId), any(), anyMap(), anyList(), any(), any());
    }

    @Test
    @DisplayName("createOrder 실패: promotionClient.applyUserCoupon 예외 → rollbackTransaction에 usedCoupons 포함")
    void createOrder_fail_coupon_apply_throws_rollback_with_coupons() {
        // given
        long userId = 1L;

        UUID productId = UUID.randomUUID();
        String productIdStr = productId.toString();
        Long userCouponId = 77L;

        OrderCreateRequest request = new OrderCreateRequest(
                OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productIdStr, 1, userCouponId)),
                BigDecimal.ZERO,
                100L
        );

        UserDto user = mock(UserDto.class);
        when(userClient.getUser(userId)).thenReturn(user);

        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(userId);
        when(userClient.getAddress(100L)).thenReturn(address);

        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(5000));
        when(product.getTags()).thenReturn(List.of("COUPON"));
        when(productClient.getProductList(List.of(productIdStr))).thenReturn(List.of(product));

        when(promotionClient.applyUserCoupon(anyLong(), anyLong(), any(BigDecimal.class)))
                .thenThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE));

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(userId, request))
                .isInstanceOf(OrderException.class);

        verify(productClient).updateStock(any());
        verify(orderRollbackService).rollbackTransaction(eq(userId), any(), anyMap(), anyList(), any(), any());
    }

    @Test
    @DisplayName("createOrder 실패: 재고 차감 호출이 실패해도 늦은 차감을 막도록 같은 주문번호로 복구를 요청한다")
    void createOrder_fail_stock_call_still_sends_rollback() {
        // given
        String productId = stubOrderable(5000);
        doThrow(new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE)).when(productClient).updateStock(any());

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(1L, standardOrder(productId, "0")))
                .isInstanceOf(OrderException.class);

        ArgumentCaptor<StockDto.Reduce> stock = ArgumentCaptor.forClass(StockDto.Reduce.class);
        verify(productClient).updateStock(stock.capture());
        verify(orderRollbackService).rollbackTransaction(eq(1L), eq(stock.getValue().getOrderNo()),
                eq(Map.of(productId, 1)), eq(List.of()), isNull(), isNull());
        assertThat(stock.getValue().getOrderNo()).isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9000", "8000.5", "8000.001"}) // 상품 5000 + 배송비 3000
    @DisplayName("createOrder 실패: 실결제 금액이 음수면 1원 미만이어도 포인트 사용·결제 전에 400으로 거절하고 보상한다")
    void createOrder_fail_amount_negative(String point) {
        // given
        String productId = stubOrderable(5000);
        lenient().when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        // when & then
        assertThatThrownBy(() -> orderCreateService.createOrder(1L, standardOrder(productId, point)))
                .isInstanceOfSatisfying(OrderException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_AMOUNT_NEGATIVE);
                    assertThat(e.getErrorCode().getStatus().value()).isEqualTo(400);
                });

        verify(userClient, never()).createPointHistory(any());
        verifyNoInteractions(paymentClient);
        verify(orderRollbackService).rollbackTransaction(eq(1L), startsWith("S"),
                eq(Map.of(productId, 1)), eq(List.of()), isNull(), isNull());
    }

    @ParameterizedTest
    // 7999.001은 DB 컬럼(소수 둘째 자리)에 반올림되면 1.00원이 되어 나중에 유료 주문으로 보일 수 있다
    @ValueSource(strings = {"8000", "7999.5", "7999.001"})
    @DisplayName("createOrder 성공: 결제할 금액이 1원 미만이면 결제창 없이 완료하고 결제 완료·주문 완료 이벤트를 하나씩 남긴다")
    void createOrder_free_completesWithoutPayment(String point) throws Exception {
        String productId = stubOrderable(5000);
        stubSave();
        when(userClient.createPointHistory(any())).thenReturn(55L);

        OrderCreateResponse response = orderCreateService.createOrder(1L, standardOrder(productId, point));

        assertThat(response).isEqualTo(new OrderCreateResponse(999L, null, true));
        verifyNoInteractions(paymentClient, orderRollbackService);
        verify(cartService).orderCartProduct(1L, Map.of(productId, 1));

        ArgumentCaptor<Order> order = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(order.capture());
        assertThat(order.getValue().getState()).isEqualTo(OrderState.COMPLETED);
        assertThat(order.getValue().getTotalRealAmount().scale()).isLessThanOrEqualTo(2);
        assertThat(order.getValue().isFree()).isTrue();

        ArgumentCaptor<OutboxEvent> events = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository, times(2)).save(events.capture());
        OutboxEvent payment = events.getAllValues().get(0);
        assertThat(payment.getEventType()).isEqualTo(KafkaTopicConstant.PAYMENT_COMPLETED);
        assertThat(payment.getMessageKey()).isEqualTo("999");
        JsonNode paid = objectMapper.readTree(payment.getPayload());
        assertThat(paid.get("orderId").asLong()).isEqualTo(999L);
        assertThat(paid.get("userId").asLong()).isEqualTo(1L);
        assertThat(paid.get("amount").asLong()).isZero();
        assertThat(paid.get("paymentId").isNull()).isTrue();
        assertThat(paid.get("success").asBoolean()).isTrue();

        OutboxEvent status = events.getAllValues().get(1);
        assertThat(status.getEventType()).isEqualTo(KafkaTopicConstant.ORDER_STATUS_CHANGED);
        assertThat(status.getMessageKey()).isEqualTo("1");
        JsonNode completed = objectMapper.readTree(status.getPayload());
        assertThat(completed.get("orderId").asLong()).isEqualTo(999L);
        assertThat(completed.get("orderState").asText()).isEqualTo("주문 완료");
        assertThat(completed.get("displayProductName").asText()).isEqualTo("상품");
    }

    @Test
    @DisplayName("createOrder: 1원이라도 남으면 결제창으로 보낸다")
    void createOrder_oneWon_goesToPayment() {
        String productId = stubOrderable(5000);
        stubSave();
        when(paymentClient.payment(any())).thenReturn(new PaymentInternalDto.Created("https://toss/1"));

        OrderCreateResponse response = orderCreateService.createOrder(1L, standardOrder(productId, "7999"));

        assertThat(response).isEqualTo(new OrderCreateResponse(999L, "https://toss/1", false));
        verifyNoInteractions(outboxEventRepository);
    }

    @Test
    @DisplayName("createOrder 실패: 0원 주문 완료 처리가 실패하면 재고·쿠폰·포인트만 되돌리고 결제는 건드리지 않는다")
    void createOrder_free_fails_compensatesWithoutPayment() {
        String productId = stubOrderable(5000);
        when(productClient.getProductList(anyList()).get(0).getTags()).thenReturn(List.of("COUPON"));
        when(promotionClient.applyUserCoupon(77L, 1L, BigDecimal.valueOf(5000))).thenReturn(BigDecimal.valueOf(5000));
        stubSave();
        when(userClient.createPointHistory(any())).thenReturn(55L);
        when(outboxEventRepository.save(any())).thenThrow(new IllegalStateException("db"));

        assertThatThrownBy(() -> orderCreateService.createOrder(1L, new OrderCreateRequest(OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productId, 1, 77L)), BigDecimal.valueOf(3000), 100L)))
                .isInstanceOf(IllegalStateException.class);

        verify(orderRollbackService).rollbackTransaction(eq(1L), startsWith("S"),
                eq(Map.of(productId, 1)), eq(List.of(77L)), eq(55L), isNull());
        verifyNoInteractions(paymentClient);
    }

    private void stubSave() {
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order saved = inv.getArgument(0, Order.class);
            ReflectionTestUtils.setField(saved, "orderId", 999L);
            return saved;
        });
    }

    private String stubOrderable(long price) {
        UUID productId = UUID.randomUUID();
        UserDto user = mock(UserDto.class);
        lenient().when(user.getPoint()).thenReturn(BigDecimal.valueOf(100_000));
        when(userClient.getUser(1L)).thenReturn(user);
        AddressDto address = mock(AddressDto.class);
        when(address.getUserId()).thenReturn(1L);
        when(userClient.getAddress(100L)).thenReturn(address);
        ProductDto product = mock(ProductDto.class);
        when(product.getProductId()).thenReturn(productId);
        when(product.getStock()).thenReturn(10);
        lenient().when(product.getDiscountedPrice()).thenReturn(BigDecimal.valueOf(price));
        lenient().when(product.getProductName()).thenReturn("상품");
        when(productClient.getProductList(anyList())).thenReturn(List.of(product));
        return productId.toString();
    }

    private OrderCreateRequest standardOrder(String productId, String point) {
        return new OrderCreateRequest(OrderType.STANDARD.name(),
                List.of(new OrderProductInfo(productId, 1, null)), new BigDecimal(point), 100L);
    }
}
