package com.omisys.payment.server.application.service;

import com.omisys.payment.server.domain.model.Payment;
import com.omisys.payment.server.domain.model.PaymentHistory;
import com.omisys.payment.server.domain.model.PaymentState;
import com.omisys.payment.server.domain.repository.PaymentHistoryRepository;
import com.omisys.payment.server.domain.repository.PaymentRepository;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.server.presentation.request.PaymentRequest;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentInternalServiceTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentHistoryRepository paymentHistoryRepository;
    @Mock private RestTemplateBuilder restTemplateBuilder;
    @Mock private RestTemplate restTemplate;

    // ✅ @InjectMocks 쓰지 않는다 (생성자에서 build()를 즉시 호출하기 때문)
    private PaymentInternalService paymentInternalService;

    @BeforeEach
    void setUp() {
        // ✅ 서비스 생성 전에 build() stub을 반드시 걸어야 한다.
        when(restTemplateBuilder.build()).thenReturn(restTemplate);

        paymentInternalService = new PaymentInternalService(
                paymentRepository,
                paymentHistoryRepository,
                restTemplateBuilder
        );

        // ✅ @Value 필드는 스프링 컨텍스트 없이 직접 주입
        ReflectionTestUtils.setField(paymentInternalService, "originalKey", "test-secret-key");
        ReflectionTestUtils.setField(paymentInternalService, "tossPaymentsUrl", "https://api.tosspayments.com/v1/payments");
        ReflectionTestUtils.setField(paymentInternalService, "SUCCESS_URL", "http://success");
        ReflectionTestUtils.setField(paymentInternalService, "FAIL_URL", "http://fail");
    }

    @Test
    @DisplayName("createPayment: Toss 결제생성 호출 → Payment 저장 + checkoutUrl 반환")
    void createPayment_success_creates_payment_and_returns_checkout_url() {
        // given
        PaymentRequest.Create request = new PaymentRequest.Create();
        request.setUserId(1L);
        request.setOrderId(10L);
        request.setOrderName("ORDER-NAME");
        request.setEmail("test@omisys.com");
        request.setAmount(10000L);

        // Toss 응답 mock
        PaymentResponse.CreateResponse responseBody = PaymentResponse.CreateResponse.builder()
                .paymentKey("pay_key_123")
                .checkout("{url=https://checkout.toss/pay/abc}")
                .build();

        when(restTemplate.exchange(
                eq("https://api.tosspayments.com/v1/payments"),
                eq(HttpMethod.POST),
                any(HttpEntity.class),
                eq(PaymentResponse.CreateResponse.class)
        )).thenReturn(ResponseEntity.ok(responseBody));

        // when
        String checkoutUrl = paymentInternalService.createPayment(request);

        // then
        assertThat(checkoutUrl).isEqualTo("https://checkout.toss/pay/abc");

        // Payment 저장 검증 (paymentKey 세팅 포함)
        ArgumentCaptor<Payment> paymentCaptor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(paymentCaptor.capture());

        Payment saved = paymentCaptor.getValue();
        assertThat(saved.getOrderId()).isEqualTo(10L);
        assertThat(saved.getUserId()).isEqualTo(1L);
        assertThat(saved.getOrderName()).isEqualTo("ORDER-NAME");
        assertThat(saved.getAmount()).isEqualTo(10000L);
        assertThat(saved.getPaymentKey()).isEqualTo("pay_key_123");
        assertThat(saved.getState()).isEqualTo(PaymentState.PENDING);

        ArgumentCaptor<HttpEntity> requestCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(
                eq("https://api.tosspayments.com/v1/payments"),
                eq(HttpMethod.POST),
                requestCaptor.capture(),
                eq(PaymentResponse.CreateResponse.class)
        );
        assertThat(requestCaptor.getValue().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Basic " + HttpHeaders.encodeBasicAuth("test-secret-key", "", StandardCharsets.UTF_8));
        PaymentRequest.CreateExt paymentRequest = (PaymentRequest.CreateExt) requestCaptor.getValue().getBody();
        assertThat(paymentRequest.getFlowMode()).isEqualTo("DIRECT");
        assertThat(paymentRequest.getMethod()).isEqualTo("CARD");
        assertThat(paymentRequest.getEasyPay()).isEqualTo("TOSSPAY");
    }

    @Test
    @DisplayName("cancelPayment: Toss 결제취소 호출 → PaymentHistory 저장 + Payment 상태 CANCEL 저장")
    void cancelPayment_success_saves_history_and_updates_state() {
        // given
        PaymentRequest.Cancel request = new PaymentRequest.Cancel();
        request.setOrderId(10L);
        request.setCancelReason("user cancel");

        PaymentRequest.Create create = new PaymentRequest.Create();
        create.setUserId(1L);
        create.setOrderId(10L);
        create.setOrderName("ORDER-NAME");
        create.setEmail("test@omisys.com");
        create.setAmount(10000L);

        Payment payment = Payment.create(create, "toss-order-id-123");
        payment.setPaymentKey("pay_key_123");

        when(paymentRepository.findByOrderId(10L)).thenReturn(Optional.of(payment));

        when(restTemplate.exchange(
                eq("https://api.tosspayments.com/v1/payments/pay_key_123/cancel"),
                eq(HttpMethod.POST),
                any(HttpEntity.class),
                eq(Object.class)
        )).thenReturn(ResponseEntity.ok().build());

        // when
        paymentInternalService.cancelPayment(request);

        // then
        ArgumentCaptor<PaymentHistory> historyCaptor = ArgumentCaptor.forClass(PaymentHistory.class);
        verify(paymentHistoryRepository).save(historyCaptor.capture());

        PaymentHistory history = historyCaptor.getValue();
        assertThat(history.getType()).isEqualTo(PaymentState.CANCEL);
        assertThat(history.getCancelReason()).isEqualTo("user cancel");

        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
        verify(paymentRepository).save(payment);

        ArgumentCaptor<HttpEntity> requestCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(
                eq("https://api.tosspayments.com/v1/payments/pay_key_123/cancel"),
                eq(HttpMethod.POST),
                requestCaptor.capture(),
                eq(Object.class)
        );
        assertThat(requestCaptor.getValue().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Basic " + HttpHeaders.encodeBasicAuth("test-secret-key", "", StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("cancelPayment: orderId로 Payment를 못 찾으면 PAYMENT_NOT_FOUND")
    void cancelPayment_not_found_throws() {
        // given
        PaymentRequest.Cancel request = new PaymentRequest.Cancel();
        request.setOrderId(10L);
        request.setCancelReason("x");

        when(paymentRepository.findByOrderId(10L)).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> paymentInternalService.cancelPayment(request))
                .isInstanceOf(PaymentException.class)
                .satisfies(ex -> {
                    PaymentException pe = (PaymentException) ex;
                    assertThat(pe.getStatusName()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND.getMessage());
                    assertThat(pe.getMessage()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND.getStatus().name());
                });
    }
}
