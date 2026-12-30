package com.omisys.order.server.infrastructure.client.fallback;

import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.product.product_dto.StockDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductClientFallbackTest {

    private ProductClientFallback fallback;

    @BeforeEach
    void setUp() {
        fallback = new ProductClientFallback();
    }

    @Test
    @DisplayName("getProductList fallback - SERVICE_UNAVAILABLE 예외 발생")
    void getProductList_fallback_throwsServiceUnavailable() {
        assertThatThrownBy(() -> fallback.getProductList(List.of("p1", "p2")))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> assertThat(((OrderException) ex).getErrorCode())
                        .isEqualTo(OrderErrorCode.SERVICE_UNAVAILABLE));
    }

    @Test
    @DisplayName("updateStock fallback - SERVICE_UNAVAILABLE 예외 발생")
    void updateStock_fallback_throwsServiceUnavailable() {
        assertThatThrownBy(() -> fallback.updateStock(new StockDto.Reduce("S1", Map.of("p1", 1))))
                .isInstanceOf(OrderException.class)
                .satisfies(ex -> assertThat(((OrderException) ex).getErrorCode())
                        .isEqualTo(OrderErrorCode.SERVICE_UNAVAILABLE));
    }

    @Test
    @DisplayName("rollbackStock fallback - 재고 복구 실패를 숨기지 않고 예외 발생 (취소를 재시도할 수 있어야 한다)")
    void rollbackStock_fallback_throwsServiceUnavailable() {
        assertThatThrownBy(() -> fallback.rollbackStock(new StockDto.Rollback("S1", Map.of("p1", 1), true)))
                .isInstanceOf(OrderException.class);
    }
}
