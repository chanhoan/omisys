package com.omisys.payment.server.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.payment.server.domain.model.Payment;
import com.omisys.payment.server.domain.model.PaymentHistory;
import com.omisys.payment.server.domain.model.PaymentState;
import com.omisys.payment.server.domain.model.outbox.OutboxEvent;
import com.omisys.payment.server.domain.repository.OutboxEventRepository;
import com.omisys.payment.server.domain.repository.PaymentHistoryRepository;
import com.omisys.payment.server.domain.repository.PaymentRepository;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.server.infrastructure.client.TossStatusClient;
import com.omisys.payment.server.infrastructure.event.PaymentCompletedEvent;
import com.omisys.payment.server.presentation.request.PaymentRequest;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.List;

@Slf4j
@Service
public class PaymentService {

    @Value("${TOSS_SECRET_KEY}")
    private String originalKey;

    @Value("${toss.base-url:https://api.tosspayments.com}/v1/payments")
    private String tossPaymentUrl;

    private final PaymentRepository paymentRepository;
    private final PaymentHistoryRepository paymentHistoryRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final TossStatusClient tossStatusClient;

    public PaymentService(
            PaymentRepository paymentRepository,
            PaymentHistoryRepository paymentHistoryRepository,
            OutboxEventRepository outboxEventRepository,
            RestTemplateBuilder restTemplateBuilder,
            ObjectMapper objectMapper,
            TossStatusClient tossStatusClient) {
        this.paymentRepository = paymentRepository;
        this.paymentHistoryRepository = paymentHistoryRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.restTemplate = restTemplateBuilder.build();
        this.objectMapper = objectMapper;
        this.tossStatusClient = tossStatusClient;
    }

    @Transactional
    public void paymentSuccessMock(String paymentKey) {
        log.info("[MOCK] Payment success for key {}", paymentKey);

        Payment payment = paymentRepository.findByPaymentKeyForUpdate(paymentKey)
                .orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

        if (payment.getState() == PaymentState.PENDING) {
            completePayment(payment);
        }
    }

    @Transactional(readOnly = true)
    public List<String> findLatestKeys(int limit) {
        return paymentRepository.findLatestKeys(limit);
    }

    @Transactional
    public PaymentResponse.Get paymentSuccess(String paymentKey) {
        log.info("Payment success for key {}", paymentKey);

        Payment payment = paymentRepository.findByPaymentKeyForUpdate(paymentKey)
                .orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

        log.info("OrderId: {}", payment.getOrderId());
        log.info("Amount: {}", payment.getAmount());

        if (payment.getState() == PaymentState.PENDING) {
            confirm(payment);
            completePayment(payment);
        } else if (payment.getState() != PaymentState.PAYMENT) {
            throw new PaymentException(PaymentErrorCode.PAYMENT_NOT_PAYABLE);
        }

        return PaymentResponse.Get.builder()
                .orderId(payment.getOrderId())
                .orderName(payment.getOrderName())
                .amount(payment.getAmount())
                .createdAt(payment.getCreatedAt())
                .build();
    }

    private void confirm(Payment payment) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBasicAuth(originalKey, "");

        PaymentRequest.Confirm body = new PaymentRequest.Confirm();
        body.setPaymentKey(payment.getPaymentKey());
        body.setOrderId(payment.getTossOrderId());
        body.setAmount(payment.getAmount());

        HttpEntity<PaymentRequest.Confirm> entity = new HttpEntity<>(body, headers);

        try {
            Object response = restTemplate.exchange(
                    tossPaymentUrl + "/confirm",
                    HttpMethod.POST,
                    entity,
                    Object.class);

            log.info("response: {}", response);
        } catch (RestClientException e) {
            log.warn("Toss 승인 실패, 결제 상태를 조회한다: paymentKey={}", payment.getPaymentKey(), e);
            // 승인은 됐지만 우리 커밋이 실패했거나 응답을 못 받은 결제일 수 있다(ALREADY_PROCESSED_PAYMENT, 타임아웃 등)
            if (!tossStatusClient.isPaid(payment.getPaymentKey())) {
                throw new PaymentException(PaymentErrorCode.INVALID_PARAMETER);
            }
        }
    }

    /** 결제 행 잠금을 쥔 트랜잭션 안에서, PENDING인 결제에만 호출한다. */
    public void completePayment(Payment payment) {
        PaymentCompletedEvent event = PaymentCompletedEvent.builder()
                .paymentId(payment.getPaymentId())
                .orderId(payment.getOrderId())
                .amount(payment.getAmount())
                .userId(payment.getUserId())
                .success(true)
                .build();

        saveOutboxEvent(payment, event);

        payment.setState(PaymentState.PAYMENT);
        PaymentHistory history = PaymentHistory.create(payment);
        paymentHistoryRepository.save(history);
    }

    public Page<PaymentResponse.Get> getAllPayments(
            Pageable pageable,
            String userId,
            String paymentKey,
            String paymentId,
            String orderId,
            String state) {
        Page<Payment> payments = paymentRepository.findBySearchOption(
                pageable,
                userId,
                paymentKey,
                paymentId,
                orderId,
                state
        );

        return payments.map(this::convertToPaymentDto);
    }

    private void saveOutboxEvent(Payment payment, PaymentCompletedEvent event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            outboxEventRepository.save(OutboxEvent.pending(
                    "Payment",
                    String.valueOf(payment.getPaymentId()),
                    KafkaTopicConstant.PAYMENT_COMPLETED,
                    String.valueOf(payment.getOrderId()),
                    payload
            ));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("OutboxEvent payload 직렬화 실패", e);
        }
    }

    private PaymentResponse.Get convertToPaymentDto(Payment payment) {
        return PaymentResponse.Get.builder()
                .paymentId(payment.getPaymentId())
                .orderId(payment.getOrderId())
                .orderName(payment.getOrderName())
                .state(payment.getState())
                .amount(payment.getAmount())
                .createdAt(payment.getCreatedAt())
                .build();
    }
}
