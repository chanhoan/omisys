package com.omisys.order.server.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.OrderProductInfo;
import com.omisys.order.server.application.service.mapper.OrderMapper;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.OrderProduct;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.domain.repository.OrderProductRepository;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import com.omisys.order.server.infrastructure.client.PaymentClient;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.PromotionClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.order.server.infrastructure.event.PaymentCompletedEvent;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import com.omisys.user_dto.infrastructure.AddressDto;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import com.omisys.user_dto.infrastructure.UserDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Slf4j(topic = "OrderService")
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderCreateService {

    private static final String COUPON_TAG = "COUPON";
    private static final String POINT_HISTORY_TYPE_USE = "사용";
    private static final String POINT_DESCRIPTION_ORDER_PAYMENT = "주문 결제";

    private final UserClient userClient;
    private final CartService cartService;
    private final OrderProductRepository orderProductRepository;
    private final OrderRepository orderRepository;
    private final ProductClient productClient;
    private final PaymentClient paymentClient;
    private final PromotionClient promotionClient;
    private final OrderRollbackService orderRollbackService;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public OrderCreateResponse createOrder(Long userId, OrderCreateRequest request) {

        Map<String, Integer> deductedProductsQuantities = new HashMap<>();
        List<Long> usedCoupons = new ArrayList<>();
        Long pointHistoryId = null;
        String orderNo = null;
        Long paymentOrderId = null;

        try {
            UserDto user = userClient.getUser(userId);

            List<String> productIds = createProductIdList(request);
            Map<String, Integer> productQuantities = createProductQuantityMap(request);

            AddressDto address = userClient.getAddress(request.getAddressId());
            validateAddress(address, userId);

            List<ProductDto> products = productClient.getProductList(productIds);

            validateUseCoupon(request, products);
            validateProductStock(products, productQuantities);

            orderNo = generateUniqueOrderNo(OrderType.valueOf(request.getOrderType()));
            // 호출이 실패로 끝나도 차감은 뒤늦게 적용될 수 있어, 호출 전에 보상 대상으로 등록한다
            deductedProductsQuantities = productQuantities;
            productClient.updateStock(new StockDto.Reduce(orderNo, productQuantities));

            Map<String, BigDecimal> productPrices = new HashMap<>();
            Map<String, String> productNames = new HashMap<>();
            products.forEach(p -> {
                String pid = p.getProductId().toString();
                productPrices.put(pid, p.getDiscountedPrice());
                productNames.put(pid, p.getProductName());
            });

            BigDecimal couponPrice = BigDecimal.ZERO;
            for (OrderProductInfo info : request.getOrderProductInfos()) {
                if (info.getUserCouponId() != null) {
                    BigDecimal linePrice = productPrices.get(info.getProductId())
                            .multiply(BigDecimal.valueOf(info.getQuantity()));
                    BigDecimal discount = promotionClient.applyUserCoupon(
                            info.getUserCouponId(), userId, linePrice);
                    couponPrice = couponPrice.add(discount);
                    usedCoupons.add(info.getUserCouponId());
                }
            }

            Order order = Order.createOrder(userId, orderNo, request, products, couponPrice, address);
            if (order.getTotalRealAmount().signum() < 0) {
                throw new OrderException(OrderErrorCode.ORDER_AMOUNT_NEGATIVE);
            }
            Long savedOrderId = orderRepository.save(order).getOrderId();

            if (request.getPointPrice() != null
                    && request.getPointPrice().compareTo(BigDecimal.ZERO) > 0) {
                PointHistoryDto pointHistoryRequest = new PointHistoryDto(userId, savedOrderId,
                        request.getPointPrice(), POINT_HISTORY_TYPE_USE, POINT_DESCRIPTION_ORDER_PAYMENT);

                pointHistoryId = validateAndUsePoint(user.getPoint(), request.getPointPrice(),
                        pointHistoryRequest);
            }

            request.getOrderProductInfos()
                    .forEach(productInfo -> createAndSaveOrderProduct(
                            productInfo, productInfo.getUserCouponId(),
                            productPrices.get(productInfo.getProductId()),
                            productNames.get(productInfo.getProductId()),
                            order));

            if (order.getType().equals(OrderType.STANDARD)) {
                cartService.orderCartProduct(userId, productQuantities);
            }

            if (order.isFree()) {
                completeWithoutPayment(order);
                return OrderCreateResponse.completed(savedOrderId);
            }

            paymentOrderId = savedOrderId;
            String checkoutUrl = payment(userId, order, user.getEmail());
            return OrderCreateResponse.of(savedOrderId, checkoutUrl);

        } catch (RuntimeException e) {
            orderRollbackService.rollbackTransaction(
                    userId, orderNo, deductedProductsQuantities, usedCoupons, pointHistoryId, paymentOrderId);
            throw e;
        }
    }

    public void validateAddress(AddressDto address, Long userId) {
        if (!address.getUserId().equals(userId)) {
            throw new OrderException(OrderErrorCode.ADDRESS_MISMATCH, address.getAddressId());
        }
    }

    private String payment(Long userId, Order order, String userEmail) {
        PaymentInternalDto.Create payment = new PaymentInternalDto.Create(
                userId, order.getOrderId(), order.getOrderNo(), userEmail,
                order.getTotalRealAmount().longValue());
        PaymentInternalDto.Created created = paymentClient.payment(payment);
        if (created == null || created.getCheckoutUrl() == null || created.getCheckoutUrl().isBlank()) {
            throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
        }
        return created.getCheckoutUrl();
    }

    // 결제 서비스 대신 결제 완료 이벤트를 내 배송을 만든다. 주문과 함께 커밋되므로 이벤트가 주문보다 먼저 나가지 않는다.
    // 주문 서비스의 결제 완료 컨슈머는 이미 완료된 주문을 건너뛰므로 알림 이벤트도 여기서 남긴다
    private void completeWithoutPayment(Order order) {
        order.complete();
        saveOutboxEvent(order, KafkaTopicConstant.PAYMENT_COMPLETED, order.getOrderId(),
                PaymentCompletedEvent.builder()
                        .orderId(order.getOrderId())
                        .userId(order.getUserId())
                        .amount(0L)
                        .success(true)
                        .build());
        saveOutboxEvent(order, KafkaTopicConstant.ORDER_STATUS_CHANGED, order.getUserId(),
                OrderMapper.toNotificationOrderDto(order, order.getOrderProducts().get(0).getProductName()));
    }

    private void saveOutboxEvent(Order order, String topic, Long messageKey, Object event) {
        try {
            outboxEventRepository.save(OutboxEvent.pending(
                    "ORDER", String.valueOf(order.getOrderId()), topic, String.valueOf(messageKey),
                    objectMapper.writeValueAsString(event)));
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize outbox payload for orderId=" + order.getOrderId(), e);
        }
    }

    private String generateUniqueOrderNo(OrderType orderType) {
        String orderNo;
        int attempts = 0;
        final int maxAttempts = 10;

        do {
            orderNo = Order.generateOrderNo(orderType);
            attempts++;
        } while (isDuplicateOrderNo(orderNo) && attempts < maxAttempts);

        if (attempts >= maxAttempts) {
            throw new OrderException(OrderErrorCode.ORDER_NO_GENERATION_FAILED, orderNo);
        }

        return orderNo;
    }

    private boolean isDuplicateOrderNo(String orderNo) {
        return orderRepository.existsByOrderNo(orderNo);
    }

    private void createAndSaveOrderProduct(
            OrderProductInfo productInfo,
            Long userCouponId,
            BigDecimal productPrice,
            String productName,
            Order order) {

        OrderProduct orderProduct = OrderProduct.createOrderProduct(
                productInfo.getProductId(),
                productPrice,
                productName,
                productInfo.getQuantity(),
                userCouponId,
                order
        );
        order.addOrderProduct(orderProduct);
        orderProductRepository.save(orderProduct);
    }

    private Long validateAndUsePoint(
            BigDecimal userPoint,
            BigDecimal pointPrice,
            PointHistoryDto pointHistoryRequest) {
        if (userPoint.compareTo(pointPrice) < 0) {
            throw new OrderException(OrderErrorCode.INSUFFICIENT_POINT);
        }
        return userClient.createPointHistory(pointHistoryRequest);
    }

    private void validateProductStock(
            List<ProductDto> products,
            Map<String, Integer> productQuantities) {
        Map<String, ProductDto> productMap = products.stream()
                .collect(
                        Collectors.toMap(product -> product.getProductId().toString(), product -> product));

        productQuantities.forEach((productid, quantity) -> {
            ProductDto product = productMap.get(productid);
            if (product == null || quantity > product.getStock()) {
                throw new OrderException(OrderErrorCode.INSUFFICIENT_STOCK, productid);
            }
        });
    }

    private void validateUseCoupon(OrderCreateRequest request, List<ProductDto> products) {
        List<String> usedCouponProductIds = request.getOrderProductInfos().stream()
                .filter(orderProductInfo -> orderProductInfo.getUserCouponId() != null)
                .map(OrderProductInfo::getProductId).toList();

        Map<String, List<String>> productTags = products.stream()
                .collect(Collectors.toMap(
                        product -> product.getProductId().toString(), ProductDto::getTags
                ));

        usedCouponProductIds.forEach(usedCouponProductId -> {
            if (productTags.get(usedCouponProductId) == null || !productTags.get(usedCouponProductId)
                    .contains(COUPON_TAG)) {
                throw new OrderException(OrderErrorCode.COUPON_NOT_APPLICABLE, usedCouponProductId);
            }
        });
    }

    private Map<String, Integer> createProductQuantityMap(OrderCreateRequest request) {
        return request.getOrderProductInfos().stream()
                .collect(Collectors.toMap(OrderProductInfo::getProductId, OrderProductInfo::getQuantity));
    }

    private List<String> createProductIdList(OrderCreateRequest request) {
        return request.getOrderProductInfos().stream()
                .map(OrderProductInfo::getProductId).toList();
    }

}
