package com.omisys.product.application.preorder;

import com.omisys.product.domain.model.PreOrder;
import com.omisys.product.domain.model.Product;
import com.omisys.product.domain.repository.jpa.PreOrderRepository;
import com.omisys.product.domain.repository.jpa.ProductRepository;
import com.omisys.product.exception.ProductErrorCode;
import com.omisys.product.exception.ProductException;
import com.omisys.product.presentation.request.PreOrderRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(PreOrderUpdateCacheTest.Config.class)
class PreOrderUpdateCacheTest {

    @Configuration
    @EnableCaching
    @Import({PreOrderService.class, PreOrderCacheService.class})
    static class Config {
        @Bean CacheManager cacheManager() { return new ConcurrentMapCacheManager("preOrder"); }
        @Bean PreOrderRepository preOrderRepository() { return mock(PreOrderRepository.class); }
        @Bean ProductRepository productRepository() { return mock(ProductRepository.class); }
    }

    @Autowired PreOrderService preOrderService;
    @Autowired PreOrderCacheService preOrderCacheService;
    @Autowired PreOrderRepository preOrderRepository;
    @Autowired ProductRepository productRepository;

    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        PreOrder preOrder = PreOrder.create(new PreOrderRequest.Create(
                productId, "title", LocalDateTime.now().minusDays(1),
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(2), 3));
        ReflectionTestUtils.setField(preOrder, "preOrderId", 1L);
        preOrder.open();
        when(preOrderRepository.findByPreOrderId(anyLong())).thenReturn(Optional.of(preOrder));

        Product product = mock(Product.class);
        when(product.getStock()).thenReturn(10);
        when(productRepository.findByProductIdAndIsDeletedFalse(productId)).thenReturn(Optional.of(product));
    }

    @Test
    void update_evictsTheEntryTheReaderUses() {
        assertThat(preOrderCacheService.getPreOrderCache(1L).availableQuantity()).isEqualTo(3);

        preOrderService.updatePreOrder(update(5));

        assertThat(preOrderCacheService.getPreOrderCache(1L).availableQuantity()).isEqualTo(5);
    }

    @Test
    void update_rejectsQuantityNotBelowProductStock() {
        assertThatThrownBy(() -> preOrderService.updatePreOrder(update(10)))
                .isInstanceOf(ProductException.class)
                .extracting(e -> ((ProductException) e).getErrorCode())
                .isEqualTo(ProductErrorCode.PREORDER_QUANTITY_CONFLICT);
    }

    @Test
    void update_allowsUnchangedQuantityAfterStockDropped() {
        Product soldDown = mock(Product.class);
        when(soldDown.getStock()).thenReturn(2);
        when(productRepository.findByProductIdAndIsDeletedFalse(productId)).thenReturn(Optional.of(soldDown));

        assertThatCode(() -> preOrderService.updatePreOrder(update(3))).doesNotThrowAnyException();
    }

    private PreOrderRequest.Update update(int quantity) {
        return new PreOrderRequest.Update(1L, productId, "title", LocalDateTime.now().minusDays(1),
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(2), quantity);
    }
}
