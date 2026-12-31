package com.omisys.payment.server.application.service;

import com.omisys.payment.server.domain.model.Payment;
import com.omisys.payment.server.domain.model.PaymentHistory;
import com.omisys.payment.server.domain.model.PaymentState;
import com.omisys.payment.server.domain.repository.PaymentHistoryRepository;
import com.omisys.payment.server.domain.repository.PaymentRepository;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.Checkout;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.omisys.payment.server.infrastructure.client.TossStatusClient;
import com.omisys.payment.server.presentation.request.PaymentRequest;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
public class PaymentInternalService {

    @Value("${TOSS_SECRET_KEY}")
    private String originalKey;

    @Value("${PAYMENT.SUCCESS_URL}")
    private String SUCCESS_URL;

    @Value("${PAYMENT.FAIL_URL}")
    private String FAIL_URL;

    @Value("${toss.base-url:https://api.tosspayments.com}/v1/payments")
    private String tossPaymentsUrl;

    private final PaymentRepository paymentRepository;
    private final PaymentHistoryRepository paymentHistoryRepository;
    private final RestTemplate restTemplate;
    private final PaymentService paymentService;
    private final TossStatusClient tossStatusClient;

    public PaymentInternalService(
            PaymentRepository paymentRepository,
            PaymentHistoryRepository paymentHistoryRepository,
            RestTemplateBuilder restTemplateBuilder,
            PaymentService paymentService,
            TossStatusClient tossStatusClient) {
        this.paymentRepository = paymentRepository;
        this.paymentHistoryRepository = paymentHistoryRepository;
        this.restTemplate = restTemplateBuilder.build();
        this.paymentService = paymentService;
        this.tossStatusClient = tossStatusClient;
    }

    public String createPayment(PaymentRequest.Create request) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBasicAuth(originalKey, "");

            String tossOrderId =
                    "order_" + request.getOrderId() + "_" +
                            UUID.randomUUID().toString().replace("-", "").substring(0, 12);

            PaymentRequest.CreateExt body = new PaymentRequest.CreateExt();
            body.setOrderId(tossOrderId);
            body.setOrderName(request.getOrderName());
            body.setAmount(request.getAmount());
            body.setSuccessUrl(SUCCESS_URL);
            // 사용자가 결제창을 닫으면 Toss는 orderId를 주지 않으므로 주문 ID를 직접 실어 둔다
            body.setFailUrl(UriComponentsBuilder.fromUriString(FAIL_URL)
                    .queryParam("shopOrderId", request.getOrderId())
                    .toUriString());

            HttpEntity<PaymentRequest.CreateExt> entity = new HttpEntity<>(body, headers);

            ResponseEntity<PaymentResponse.CreateResponse> response = restTemplate.exchange(
                    tossPaymentsUrl, HttpMethod.POST, entity, PaymentResponse.CreateResponse.class
            );

            Payment payment = Payment.create(request, tossOrderId);
            payment.setPaymentKey(Objects.requireNonNull(response.getBody()).getPaymentKey());

            String checkoutUrl = parseCheckoutUrl(response.getBody().getCheckout());

            paymentRepository.save(payment);
            return checkoutUrl;
        } catch (Exception e) {
            log.error(e.getMessage());
            throw new PaymentException(PaymentErrorCode.INVALID_PARAMETER);
        }
    }

    /**
     * 결제 대기 주문의 결제창을 다시 연다. 승인할 수 있는(PENDING) 결제 행은 주문당 하나만 남긴다.
     * 나머지는 FAILED로 닫혀 paymentSuccess가 승인 전에 거절한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Checkout checkout(PaymentRequest.Create request) {
        List<Payment> payments = paymentRepository.findAllByOrderIdForUpdate(request.getOrderId());
        if (payments.isEmpty()) {
            // 잠글 행이 없으면 동시 요청이 세션을 두 개 만들 수 있다. 주문은 결제 행이 저장된 뒤에만 커밋된다
            throw new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND);
        }

        boolean payable = true;
        Payment open = null;
        String checkoutUrl = null;
        for (Payment payment : payments) {
            switch (payment.getState()) {
                case FAILED -> { }
                case PENDING -> {
                    TossStatusClient.Session session = tossStatusClient.find(payment.getPaymentKey());
                    if (session.paid()) {
                        paymentService.completePayment(payment);
                        payable = false;
                    } else if (session.checkoutUrl() == null) {
                        payment.setState(PaymentState.FAILED);
                    } else {
                        if (open != null) {
                            open.setState(PaymentState.FAILED);
                        }
                        open = payment;
                        checkoutUrl = session.checkoutUrl();
                    }
                }
                // CANCEL은 취소가 시작된 주문이다. 포인트·재고가 이미 풀렸을 수 있어 다시 결제받지 않는다
                default -> payable = false;
            }
        }

        if (!payable) {
            if (open != null) {
                open.setState(PaymentState.FAILED);
            }
            return new Checkout(false, null);
        }
        return new Checkout(true, open != null ? checkoutUrl : createPayment(request));
    }

    private String parseCheckoutUrl(Object checkout) {
        return checkout.toString().replace("{url=", "").replace("}", "");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SettleResult cancelPayment(PaymentRequest.Cancel request) {
        List<Payment> payments = paymentRepository.findAllByOrderIdForUpdate(request.getOrderId());
        if (payments.isEmpty()) {
            return SettleResult.NOT_FOUND;
        }

        SettleResult result = SettleResult.UNPAID;
        for (Payment payment : payments) {
            if (payment.getState() == PaymentState.FAILED) {
                continue;
            }
            if (payment.getState() == PaymentState.PENDING && !tossStatusClient.isPaid(payment.getPaymentKey())) {
                closeUnpaid(payment);
                continue;
            }
            if (payment.getState() != PaymentState.CANCEL) {
                refund(payment, request.getCancelReason());
            }
            result = SettleResult.CANCELED;
        }
        return result;
    }

    /** 결제되지 않은 주문의 결제를 닫는다. Toss에서 이미 승인된 결제는 취소하지 않고 결제 완료로 맞춘다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SettleResult expirePayment(Long orderId) {
        List<Payment> payments = paymentRepository.findAllByOrderIdForUpdate(orderId);
        if (payments.isEmpty()) {
            return SettleResult.NOT_FOUND;
        }

        boolean paid = false;
        boolean canceled = false;
        for (Payment payment : payments) {
            switch (payment.getState()) {
                case PAYMENT -> paid = true;
                case CANCEL -> canceled = true;
                case FAILED -> { }
                case PENDING -> {
                    if (tossStatusClient.isPaid(payment.getPaymentKey())) {
                        paymentService.completePayment(payment);
                        paid = true;
                    } else {
                        closeUnpaid(payment);
                    }
                }
                default -> throw new PaymentException(PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);
            }
        }
        if (paid) {
            return SettleResult.PAID;
        }
        return canceled ? SettleResult.CANCELED : SettleResult.UNPAID;
    }

    // Toss 세션은 열려 있어도, 뒤늦은 성공 콜백은 paymentSuccess가 승인 전에 이 상태를 보고 거절한다
    private void closeUnpaid(Payment payment) {
        payment.setState(PaymentState.CANCEL);
    }

    private void refund(Payment payment, String cancelReason) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBasicAuth(originalKey, "");

            PaymentRequest.Cancel body = new PaymentRequest.Cancel();
            body.setCancelReason(cancelReason);

            HttpEntity<PaymentRequest.Cancel> entity = new HttpEntity<>(body, headers);

            restTemplate.exchange(
                    tossPaymentsUrl + "/" + payment.getPaymentKey() + "/cancel",
                    HttpMethod.POST,
                    entity,
                    Object.class
            );
        } catch (HttpClientErrorException e) {
            // Toss는 환불했지만 우리 커밋이 실패했던 결제의 재시도다
            if (!e.getResponseBodyAsString().contains("\"ALREADY_CANCELED_PAYMENT\"")) {
                log.error("Toss 환불 거절: orderId={}", payment.getOrderId(), e);
                throw new PaymentException(PaymentErrorCode.INVALID_PARAMETER);
            }
        } catch (RestClientException e) {
            log.error("Toss 환불 실패: orderId={}", payment.getOrderId(), e);
            throw new PaymentException(PaymentErrorCode.INVALID_PARAMETER);
        }

        paymentHistoryRepository.save(PaymentHistory.cancel(payment, cancelReason));
        payment.setState(PaymentState.CANCEL);
    }

    public PaymentResponse.Get getPaymentAndHistoryByOrderId(Long orderId) {
        Payment payment = paymentRepository.findAllByOrderId(orderId).stream()
                .max(Comparator.comparing((Payment p) -> p.getState() == PaymentState.PAYMENT)
                        .thenComparing(p -> p.getState() != PaymentState.FAILED)
                        .thenComparing(Payment::getPaymentId))
                .orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

        List<PaymentHistory> histories = paymentHistoryRepository.findByPayment_PaymentId(payment.getPaymentId());

        return PaymentResponse.Get.builder()
                .paymentId(payment.getPaymentId())
                .orderId(payment.getOrderId())
                .orderName(payment.getOrderName())
                .state(payment.getState())
                .amount(payment.getAmount())
                .createdAt(payment.getCreatedAt())
                .histories(histories.stream()
                        .map(this::convertToPaymentDto)
                        .toList())
                .build();
    }

    private PaymentResponse.PaymentHistoryDto convertToPaymentDto(PaymentHistory history) {

        return PaymentResponse.PaymentHistoryDto.builder()
                .amount(history.getAmount())
                .type(history.getType())
                .cancelReason(history.getCancelReason())
                .createdAt(history.getCreatedAt())
                .build();
    }

}
