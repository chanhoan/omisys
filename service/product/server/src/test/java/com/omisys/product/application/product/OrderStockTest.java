package com.omisys.product.application.product;

import com.omisys.product.application.preorder.DistributedLockComponent;
import com.omisys.product.domain.model.OrderStock;
import com.omisys.product.domain.model.OrderStockStatus;
import com.omisys.product.domain.model.Product;
import com.omisys.product.domain.repository.jpa.OrderStockRepository;
import com.omisys.product.domain.repository.jpa.ProductRepository;
import com.omisys.product.exception.ProductControllerAdvice;
import com.omisys.product.exception.ProductErrorCode;
import com.omisys.product.exception.ProductException;
import com.omisys.product.infrastructure.client.ReviewClient;
import com.omisys.product.presentation.controller.ProductInternalController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 주문번호 단위로 재고 차감·복구가 한 번씩만 적용되는지 확인한다. */
class OrderStockTest {

    private static final String ORDER_NO = "S20260101000000123456";

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final OrderStockRepository orderStockRepository = mock(OrderStockRepository.class);
    private final ProductService productService =
            new ProductService(productRepository, orderStockRepository, mock(ReviewClient.class));
    private final Map<String, OrderStockStatus> records = new HashMap<>();
    private final Product product = Product.builder().originalPrice(BigDecimal.TEN).stock(10).build();
    private final Map<String, Integer> quantities = Map.of(product.getProductId().toString(), 3);

    @BeforeEach
    void setUp() {
        when(productRepository.findByProductIdAndIsDeletedFalse(product.getProductId()))
                .thenAnswer(inv -> product.isDeleted() ? Optional.empty() : Optional.of(product));
        when(productRepository.findById(product.getProductId())).thenReturn(Optional.of(product));
        when(orderStockRepository.findById(anyString())).thenAnswer(inv ->
                Optional.ofNullable(records.get(inv.<String>getArgument(0)))
                        .map(status -> new OrderStock(inv.getArgument(0), status)));
        when(orderStockRepository.existsById(anyString())).thenAnswer(inv -> records.containsKey(inv.<String>getArgument(0)));
        when(orderStockRepository.save(any())).thenAnswer(inv -> {
            OrderStock saved = inv.getArgument(0);
            records.put(saved.getOrderNo(), saved.getStatus());
            return saved;
        });
        when(orderStockRepository.markRestored(anyString())).thenAnswer(inv ->
                records.replace(inv.getArgument(0), OrderStockStatus.DEDUCTED, OrderStockStatus.RESTORED) ? 1 : 0);
    }

    @Test
    @DisplayName("같은 주문의 차감이 반복되면 한 번만 적용한다")
    void deduct_twice_appliesOnce() {
        productService.reduceStock(ORDER_NO, quantities);
        productService.reduceStock(ORDER_NO, quantities);

        assertThat(product.getStock()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("차감된 주문의 복구가 반복되면 한 번만 되돌린다")
    void rollback_twice_appliesOnce(boolean orderCommitted) {
        productService.reduceStock(ORDER_NO, quantities);

        productService.rollbackStock(ORDER_NO, quantities, orderCommitted);
        productService.rollbackStock(ORDER_NO, quantities, orderCommitted);

        assertThat(product.getStock()).isEqualTo(10);
    }

    @Test
    @DisplayName("주문 생성 실패로 복구가 먼저 오면 재고는 그대로 두고, 늦게 도착한 차감을 거절한다")
    void rollbackBeforeDeduct_refusesLateDeduct() {
        productService.rollbackStock(ORDER_NO, quantities, false);
        assertThat(product.getStock()).isEqualTo(10);

        assertThatThrownBy(() -> productService.reduceStock(ORDER_NO, quantities))
                .isInstanceOfSatisfying(ProductException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ProductErrorCode.STOCK_ALREADY_RESTORED));
        assertThat(product.getStock()).isEqualTo(10);
    }

    @Test
    @DisplayName("기록 도입 전에 커밋된 주문의 취소는 전달된 수량을 한 번만 복구한다")
    void rollbackCommittedOrderWithoutRecord_restoresOnce() {
        productService.rollbackStock(ORDER_NO, quantities, true);
        productService.rollbackStock(ORDER_NO, quantities, true);

        assertThat(product.getStock()).isEqualTo(13);
    }

    @Test
    @DisplayName("재고가 부족하면 차감 기록을 남기지 않는다")
    void deduct_insufficient_leavesNoRecord() {
        assertThatThrownBy(() -> productService.reduceStock(ORDER_NO, Map.of(product.getProductId().toString(), 11)))
                .isInstanceOf(ProductException.class);

        assertThat(records).isEmpty();
    }

    @Test
    @DisplayName("삭제되거나 없는 상품이 있어도 주문 취소를 막지 않는다")
    void rollback_deletedOrMissingProduct_doesNotFail() {
        productService.reduceStock(ORDER_NO, quantities);
        product.isDelete();

        productService.rollbackStock(ORDER_NO,
                Map.of(product.getProductId().toString(), 3, UUID.randomUUID().toString(), 1), true);

        assertThat(product.getStock()).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(strings = {"reduce-stock", "rollback-stock"})
    @DisplayName("주문번호가 없는 이전 형식 요청은 재고를 건드리지 않고 400으로 거절한다")
    void legacyBody_isRejected(String path) throws Exception {
        DistributedLockComponent lock = mock(DistributedLockComponent.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ProductInternalController(
                        productService, new ProductLockService(lock, productService)))
                .setControllerAdvice(new ProductControllerAdvice()).build();

        mvc.perform(post("/internal/products/" + path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"" + product.getProductId() + "\":1}")).andExpect(status().isBadRequest());

        verifyNoInteractions(lock);
    }
}
