package com.omisys.order.server.domain.model;

import com.omisys.common.domain.entity.BaseEntity;
import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.OrderProductInfo;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.user_dto.infrastructure.AddressDto;
import com.omisys.user_dto.infrastructure.UserDto;
import com.omisys.user_dto.infrastructure.UserDto.UserRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import lombok.*;
import org.hibernate.annotations.SQLRestriction;

@Entity
@Getter
@Builder(access = AccessLevel.PROTECTED)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "P_ORDER",
        uniqueConstraints = @UniqueConstraint(columnNames = "order_no", name = "UK_ORDER_NO"),
        indexes = @Index(name = "idx_p_order_user_id", columnList = "user_id"))
@SQLRestriction("is_deleted = false")
public class Order extends BaseEntity {

    private static final BigDecimal FREE_SHIPPING_THRESHOLD = new BigDecimal("20000");
    private static final BigDecimal SHIPPING_AMOUNT = new BigDecimal("3000");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long orderId;

    @Column(nullable = false)
    private Long userId;

    @Setter
    @Column(nullable = true)
    private Long paymentId;

    @Column(nullable = false, unique = true, length = 50)
    private String orderNo;

    @Column(nullable = false, length = 50)
    @Enumerated(value = EnumType.STRING)
    private OrderType type;

    @Column(nullable = false, length = 50)
    @Enumerated(value = EnumType.STRING)
    private OrderState state;

    @Column(nullable = false)
    private Integer totalQuantity;

    @Column(nullable = false)
    private BigDecimal totalAmount;

    @Column(nullable = false)
    private BigDecimal shippingAmount;

    @Column(nullable = false)
    private BigDecimal totalRealAmount;

    @Column(nullable = false, columnDefinition = "int default 0")
    private BigDecimal pointPrice;

    @Column(nullable = false, columnDefinition = "int default 0")
    private BigDecimal couponPrice;

    @Column(nullable = true, length = 255)
    private String invoiceNumber;

    @Column(nullable = false, length = 100)
    private String addressAlias;

    @Column(nullable = false, length = 100)
    private String recipient;

    @Column(nullable = false, length = 100)
    private String phoneNumber;

    @Column(nullable = false, length = 255)
    private String zipcode;

    @Column(nullable = false, length = 255)
    private String shippingAddress;

    @Column(nullable = false)
    @Builder.Default
    private Boolean isDeleted = false;

    @OneToMany(mappedBy = "order")
    @Builder.Default
    private List<OrderProduct> orderProducts = new ArrayList<>();

    public void addOrderProduct(OrderProduct orderProduct) {
        orderProducts.add(orderProduct);
    }

    public void cancel() {
        state = OrderState.CANCELED;
    }

    public void complete() {
        state = OrderState.COMPLETED;
    }

    /** 결제 요청에 싣는 원 단위 금액이 0원이라 결제 정보 없이 완료되는 주문이다. */
    public boolean isFree() {
        return totalRealAmount.longValue() == 0;
    }

    public void updateState(OrderState state) {
        validateNotCanceled();
        this.state = state;
    }

    /** 배송 진행을 앞으로만 반영한다. 중복·역순 이벤트와 취소·확정된 주문은 그대로 둔다. */
    public void advanceDelivery(OrderState deliveryState) {
        // 배송은 결제 뒤에만 생기므로 결제 완료 이벤트가 아직 반영되지 않은 것이다. 재시도하게 한다
        if (state == OrderState.PENDING_PAYMENT) {
            throw new OrderException(OrderErrorCode.EVENT_PROCESSING_FAILED);
        }
        // OrderState는 진행 순서대로 선언돼 있고 CANCELED가 마지막이다
        if (state.compareTo(deliveryState) < 0) {
            state = deliveryState;
        }
    }

    public void confirmPurchase() {
        if (state != OrderState.DELIVERED) {
            throw new OrderException(OrderErrorCode.ORDER_NOT_DELIVERED, orderId);
        }
        state = OrderState.PURCHASE_CONFIRMED;
    }

    public void delete() {
        isDeleted = true;
    }

    public void updateAddress(AddressDto address) {
        this.addressAlias = address.getAlias();
        this.recipient = address.getRecipient();
        this.phoneNumber = address.getPhoneNumber();
        this.zipcode = address.getZipcode();
        this.shippingAddress = address.getAddress();
    }

    public void registerOrderInvoiceNumber(String invoiceNumber) {
        validateNotCanceled();
        this.invoiceNumber = invoiceNumber;
        this.state = OrderState.SHIPPING;
    }


    public static Order createOrder(Long userId, String orderNo, OrderCreateRequest request,
                                    List<ProductDto> products, BigDecimal couponPrice, AddressDto address) {

        final PriceInfo priceInfo = calculatePrice(request, products, couponPrice);

        return Order.builder()
                .userId(userId)
                .orderNo(orderNo)
                .type(OrderType.valueOf(request.getOrderType()))
                .state(OrderState.PENDING_PAYMENT)
                .totalQuantity(priceInfo.totalQuantity)
                .totalAmount(priceInfo.totalAmount)
                .shippingAmount(priceInfo.shippingAmount)
                .totalRealAmount(priceInfo.totalRealAmount)
                .pointPrice(request.getPointPrice() != null ? request.getPointPrice() : BigDecimal.ZERO)
                .couponPrice(couponPrice != null ? couponPrice : BigDecimal.ZERO)
                .addressAlias(address.getAlias())
                .recipient(address.getRecipient())
                .phoneNumber(address.getPhoneNumber())
                .zipcode(address.getZipcode())
                .shippingAddress(address.getAddress())
                .build();
    }

    private static PriceInfo calculatePrice(OrderCreateRequest request, List<ProductDto> products,
                                            BigDecimal couponPrice) {
        Map<String, BigDecimal> productPrices = products.stream().collect(
                Collectors.toMap(
                        product -> product.getProductId().toString(),
                        ProductDto::getDiscountedPrice)
        );

        final int totalQuantity = request.getOrderProductInfos().stream()
                .mapToInt((OrderProductInfo::getQuantity)).sum();

        final BigDecimal totalProductAmount = request.getOrderProductInfos().stream()
                .map(orderProductInfo -> BigDecimal.valueOf(orderProductInfo.getQuantity())
                        .multiply(productPrices.get(orderProductInfo.getProductId())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        final BigDecimal shippingAmount = totalProductAmount.compareTo(FREE_SHIPPING_THRESHOLD) >= 0
                ? BigDecimal.ZERO
                : SHIPPING_AMOUNT;

        final BigDecimal totalAmount = totalProductAmount.add(shippingAmount);

        // DB 컬럼 자릿수로 미리 내린다. 저장할 때 0.999가 1.00으로 반올림되면 isFree의 답이 달라진다
        final BigDecimal totalRealAmount = totalAmount
                .subtract(request.getPointPrice() != null ? request.getPointPrice() : BigDecimal.ZERO)
                .subtract(couponPrice != null ? couponPrice : BigDecimal.ZERO)
                .setScale(2, RoundingMode.FLOOR);

        return new PriceInfo(totalQuantity, totalAmount, shippingAmount, totalRealAmount);
    }

    public static String generateOrderNo(OrderType orderType) {
        String orderTypePrefix = switch (orderType) {
            case PREORDER -> OrderType.PREORDER.getPrefix();
            case RAFFLE -> OrderType.RAFFLE.getPrefix();
            case STANDARD -> OrderType.STANDARD.getPrefix();
            default -> throw new OrderException(OrderErrorCode.ORDER_NO_GENERATION_FAILED);
        };
        DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
        String currentTime = LocalDateTime.now().format(dateFormat);
        String randomNumber = generateRandomNumber();
        return orderTypePrefix + currentTime + randomNumber;
    }

    private static String generateRandomNumber() {
        // 번호가 겹치면 나중 주문의 보상이 먼저 만든 주문의 재고를 되돌린다.
        return String.format("%012d", ThreadLocalRandom.current().nextLong(1_000_000_000_000L));
    }

    public void validateOrderPermission(UserDto user) {
        if (!this.userId.equals(user.getUserId()) && user.getRole()
                .equals(UserRole.ROLE_USER.name())) {
            throw new OrderException(OrderErrorCode.ORDER_PERMISSION_DENIED);
        }
    }

    /** 관리자도 대신할 수 없는 동작에 쓴다. */
    public void validateOwner(Long userId) {
        if (!this.userId.equals(userId)) {
            throw new OrderException(OrderErrorCode.ORDER_PERMISSION_DENIED);
        }
    }

    public void validateOrderUpdate() {
        if (!state.equals(OrderState.PENDING_PAYMENT)
                && !state.equals(OrderState.COMPLETED)) {
            throw new OrderException(OrderErrorCode.ORDER_CANNOT_CANCEL_WHILE_SHIPPING, orderId);
        }
    }

    private void validateNotCanceled() {
        if (state == OrderState.CANCELED) {
            throw new OrderException(OrderErrorCode.ORDER_CANCELED, orderId);
        }
    }

    public void validateOrderDelete() {
        if (!state.equals(OrderState.PURCHASE_CONFIRMED)) {
            throw new OrderException(OrderErrorCode.ORDER_CANNOT_DELETE, orderId);
        }
    }

    @AllArgsConstructor
    private static class PriceInfo {

        private final int totalQuantity;
        private final BigDecimal totalAmount;
        private final BigDecimal shippingAmount;
        private final BigDecimal totalRealAmount;

    }


}