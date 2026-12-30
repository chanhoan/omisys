package com.omisys.payment.server.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.payment.server.domain.model.Payment;
import com.omisys.payment.server.domain.repository.OutboxEventRepository;
import com.omisys.payment.server.domain.repository.PaymentHistoryRepository;
import com.omisys.payment.server.domain.repository.PaymentRepository;
import com.omisys.payment.server.infrastructure.client.TossStatusClient;
import com.omisys.payment.server.presentation.request.PaymentRequest;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** @Value 플레이스홀더를 실제 스프링 컨텍스트로 해석해 Toss 호출 URL을 확인한다. */
class TossBaseUrlTest {

    private final RestTemplate restTemplate = mock(RestTemplate.class);
    private final PaymentRepository paymentRepository = mock(PaymentRepository.class);

    @Test
    void default_base_url_is_real_toss() {
        verifyTossUrls(runner(), "https://api.tosspayments.com/v1/payments");
    }

    @Test
    void custom_base_url_is_used_for_create_confirm_and_cancel() {
        verifyTossUrls(runner().withPropertyValues("toss.base-url=http://localhost:9999"),
                "http://localhost:9999/v1/payments");
    }

    private ApplicationContextRunner runner() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class);
        when(builder.build()).thenReturn(restTemplate);
        return new ApplicationContextRunner()
                .withPropertyValues("TOSS_SECRET_KEY=key",
                        "PAYMENT.SUCCESS_URL=http://success", "PAYMENT.FAIL_URL=http://fail")
                .withBean(RestTemplateBuilder.class, () -> builder)
                .withBean(ObjectMapper.class)
                .withBean(PaymentRepository.class, () -> paymentRepository)
                .withBean(PaymentHistoryRepository.class, () -> mock(PaymentHistoryRepository.class))
                .withBean(OutboxEventRepository.class, () -> mock(OutboxEventRepository.class))
                .withBean(TossStatusClient.class, () -> mock(TossStatusClient.class))
                .withBean(PaymentService.class)
                .withBean(PaymentInternalService.class);
    }

    private void verifyTossUrls(ApplicationContextRunner runner, String url) {
        PaymentRequest.Create create = new PaymentRequest.Create();
        create.setUserId(1L);
        create.setOrderId(10L);
        create.setOrderName("ORDER-NAME");
        create.setAmount(10000L);
        Payment payment = Payment.create(create, "toss-order-id");
        payment.setPaymentKey("key1");
        when(paymentRepository.findByPaymentKeyForUpdate("key1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment));
        when(restTemplate.exchange(any(String.class), eq(HttpMethod.POST), any(HttpEntity.class),
                eq(PaymentResponse.CreateResponse.class)))
                .thenReturn(ResponseEntity.ok(PaymentResponse.CreateResponse.builder()
                        .paymentKey("key1").checkout("{url=http://checkout}").build()));

        PaymentRequest.Cancel cancel = new PaymentRequest.Cancel();
        cancel.setOrderId(10L);
        cancel.setCancelReason("reason");

        runner.run(context -> {
            context.getBean(PaymentInternalService.class).createPayment(create);
            context.getBean(PaymentService.class).paymentSuccess("key1");
            context.getBean(PaymentInternalService.class).cancelPayment(cancel);
        });

        verify(restTemplate).exchange(eq(url), eq(HttpMethod.POST), any(HttpEntity.class),
                eq(PaymentResponse.CreateResponse.class));
        verify(restTemplate).exchange(eq(url + "/confirm"), eq(HttpMethod.POST), any(HttpEntity.class),
                eq(Object.class));
        verify(restTemplate).exchange(eq(url + "/key1/cancel"), eq(HttpMethod.POST), any(HttpEntity.class),
                eq(Object.class));
    }
}
