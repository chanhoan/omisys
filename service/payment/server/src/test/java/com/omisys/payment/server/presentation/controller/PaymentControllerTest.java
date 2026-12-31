package com.omisys.payment.server.presentation.controller;

import com.omisys.payment.server.application.service.PaymentService;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.omisys.payment.server.application.service.PaymentInternalService;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.server.exception.PaymentExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentControllerTest {

    @Mock private PaymentService paymentService;

    private PaymentController paymentController;

    @BeforeEach
    void setUp() {
        paymentController = new PaymentController(paymentService);
        ReflectionTestUtils.setField(paymentController, "frontendBaseUrl", "http://localhost:3000/");
    }

    @Test
    void paymentSuccess_confirmsPaymentThenRedirectsToFrontendResult() {
        when(paymentService.paymentSuccess("payment-key"))
                .thenReturn(PaymentResponse.Get.builder().orderId(20L).build());

        var response = paymentController.paymentSuccess("payment-key");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation())
                .hasToString("http://localhost:3000/checkout/result?status=success&orderId=20");
    }

    @Test
    void paymentFail_redirectsToFrontendResultWithoutPaymentKey() {
        var response = paymentController.paymentFail("PAY_PROCESS_CANCELED", "결제가 취소되었습니다.", null, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation().getPath()).isEqualTo("/checkout/result");
        assertThat(response.getHeaders().getLocation().getQuery())
                .isEqualTo("status=fail&reason=결제가 취소되었습니다.");
        verifyNoInteractions(paymentService);
    }

    @Test
    void paymentFail_sendsOurOrderIdEvenWhenTossOmitsOrderId() {
        var response = paymentController.paymentFail("PAY_PROCESS_CANCELED", "취소", null, "20");

        assertThat(response.getHeaders().getLocation().getQuery()).isEqualTo("status=fail&orderId=20&reason=취소");
    }

    @Test
    void paymentFail_readsOrderIdFromTossOrderId() {
        var response = paymentController.paymentFail("REJECT_CARD_PAYMENT", "거절", "order_20_0a1b2c3d4e5f", null);

        assertThat(response.getHeaders().getLocation().getQuery()).isEqualTo("status=fail&orderId=20&reason=거절");
    }

    @Test
    void paymentFail_dropsMalformedOrderId() {
        var response = paymentController.paymentFail("CODE", "실패", "abc", "1&status=success");

        assertThat(response.getHeaders().getLocation().getQuery()).isEqualTo("status=fail&reason=실패");
        verifyNoInteractions(paymentService);
    }

    @Test
    void paymentSuccess_rejected_redirectsToFrontendFailResult() {
        when(paymentService.paymentSuccess("payment-key"))
                .thenThrow(new PaymentException(PaymentErrorCode.PAYMENT_NOT_PAYABLE));

        var response = paymentController.paymentSuccess("payment-key");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation().getQuery())
                .isEqualTo("status=fail&reason=" + PaymentErrorCode.PAYMENT_NOT_PAYABLE.getMessage());
    }

    @Test
    void paymentSuccess_unexpectedError_redirectsWithoutLeakingDetails() {
        when(paymentService.paymentSuccess("payment-key")).thenThrow(new IllegalStateException("db detail"));

        var response = paymentController.paymentSuccess("payment-key");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation().getQuery())
                .startsWith("status=fail").doesNotContain("db detail");
    }

    @Test
    void paymentException_returnsRealHttpStatus() throws Exception {
        PaymentInternalService internalService = mock(PaymentInternalService.class);
        when(internalService.getPaymentAndHistoryByOrderId(10L))
                .thenThrow(new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
        when(internalService.expirePayment(10L))
                .thenThrow(new PaymentException(PaymentErrorCode.PAYMENT_STATUS_UNKNOWN));
        when(internalService.expirePayment(11L)).thenReturn(SettleResult.NOT_FOUND);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PaymentInternalController(internalService))
                .setControllerAdvice(new PaymentExceptionHandler()).build();

        mvc.perform(get("/internal/payments/10")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.statusName").value("NOT_FOUND"));
        mvc.perform(post("/internal/payments/10/expire")).andExpect(status().isServiceUnavailable());
        mvc.perform(post("/internal/payments/11/expire")).andExpect(status().isOk())
                .andExpect(content().json("\"NOT_FOUND\""));
    }
}
