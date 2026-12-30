package com.omisys.order.server.presentation.controller;

import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import com.omisys.order.server.application.service.OrderCreateService;
import com.omisys.order.server.application.service.OrderService;
import com.omisys.order.server.exception.BusinessExceptionHandler;
import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.presentation.response.OrderCreateResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderControllerRoutingTest {

    private final OrderCreateService orderCreateService = mock(OrderCreateService.class);
    private final OrderService orderService = mock(OrderService.class);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new OrderController(orderCreateService, orderService))
            .setControllerAdvice(new BusinessExceptionHandler())
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .build();

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtClaim(1L, "user", "ROLE_USER"), null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("purchase-confirm은 관리자용 /{orderState}가 아니라 구매 확정으로 연결된다")
    void purchaseConfirm() throws Exception {
        when(orderService.confirmPurchase(1L, 10L)).thenReturn(10L);

        mockMvc.perform(patch("/api/orders/10/purchase-confirm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(10));

        verify(orderService, never()).updateOrderState(any(), any(), any());
    }

    @Test
    @DisplayName("checkout은 주문 생성과 같은 모양의 응답을 200으로 준다")
    void checkout() throws Exception {
        when(orderService.checkout(1L, 10L)).thenReturn(OrderCreateResponse.of(10L, "https://toss/1"));

        mockMvc.perform(post("/api/orders/10/checkout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(10))
                .andExpect(jsonPath("$.data.checkoutUrl").value("https://toss/1"));
    }

    @Test
    @DisplayName("구매 확정 409는 statusName CONFLICT로 응답한다")
    void purchaseConfirm_conflict() throws Exception {
        when(orderService.confirmPurchase(1L, 10L))
                .thenThrow(new OrderException(OrderErrorCode.ORDER_NOT_DELIVERED, 10L));

        mockMvc.perform(patch("/api/orders/10/purchase-confirm"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.statusName").value("CONFLICT"));
    }
}
