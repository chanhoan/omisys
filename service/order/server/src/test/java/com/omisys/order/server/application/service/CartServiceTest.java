package com.omisys.order.server.application.service;

import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.order.server.infrastructure.client.UserClient;
import com.omisys.order.server.presentation.response.CartProductResponse;
import com.omisys.product.product_dto.ProductDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 장바구니 조회가 비어 있는 경우와 상품이 있는 경우를 확인한다. */
class CartServiceTest {

    private static final long USER_ID = 1L;
    private static final String REDIS_KEY = "cart:" + USER_ID;

    private final RedisTemplate<String, Map<String, Integer>> cartTemplate = mock(RedisTemplate.class);
    private final HashOperations<String, String, Integer> hashOps = mock(HashOperations.class);
    private final ProductClient productClient = mock(ProductClient.class);
    private final UserClient userClient = mock(UserClient.class);

    private CartService cartService;

    @BeforeEach
    void setUp() {
        doReturn(hashOps).when(cartTemplate).opsForHash();
        cartService = new CartService(cartTemplate, productClient, userClient);
    }

    @Test
    @DisplayName("장바구니가 비어 있으면 빈 목록을 반환하고 상품 조회를 하지 않는다")
    void getCart_returnsEmptyList_whenCartIsEmpty() {
        // Arrange
        when(hashOps.entries(REDIS_KEY)).thenReturn(Map.of());

        // Act
        List<CartProductResponse> result = cartService.getCart(USER_ID);

        // Assert
        assertThat(result).isEmpty();
        verify(productClient, never()).getProductList(anyList());
    }

    @Test
    @DisplayName("장바구니에 상품이 있으면 상품 정보와 수량을 함께 반환한다")
    void getCart_returnsProductWithQuantity_whenCartHasItem() {
        // Arrange
        UUID productId = UUID.randomUUID();
        when(hashOps.entries(REDIS_KEY)).thenReturn(Map.of(productId.toString(), 2));
        ProductDto product = ProductDto.builder()
                .productId(productId)
                .productName("테스트 상품")
                .build();
        when(productClient.getProductList(eq(List.of(productId.toString()))))
                .thenReturn(List.of(product));

        // Act
        List<CartProductResponse> result = cartService.getCart(USER_ID);

        // Assert
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getProductId()).isEqualTo(productId.toString());
        assertThat(result.get(0).getName()).isEqualTo("테스트 상품");
        assertThat(result.get(0).getQuantity()).isEqualTo(2);
    }
}
