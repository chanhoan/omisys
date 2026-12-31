package com.omisys.payment.server.presentation.controller;

import com.omisys.common.domain.response.ApiResponse;
import com.omisys.payment.server.application.service.PaymentService;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.server.presentation.response.PaymentResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Validated
@RestController
@RequiredArgsConstructor
public class PaymentController {

    private static final Pattern TOSS_ORDER_ID = Pattern.compile("order_(\\d+)_[0-9a-f]+");

    private final PaymentService paymentService;

    @Value("${FRONTEND_BASE_URL:http://localhost:3000}")
    private String frontendBaseUrl;

    @GetMapping("/payments/success")
    public ResponseEntity<Void> paymentSuccess(@RequestParam String paymentKey) {
        // 브라우저가 직접 여는 주소라 오류 응답 대신 결과 화면으로 보낸다
        try {
            PaymentResponse.Get response = paymentService.paymentSuccess(paymentKey);
            return redirectToFrontend("success", response.getOrderId().toString(), null);
        } catch (PaymentException e) {
            log.error("결제 승인 처리 실패: {}", e.getErrorCode());
            return redirectToFrontend("fail", null, e.getErrorCode().getMessage());
        } catch (RuntimeException e) {
            log.error("결제 승인 처리 중 예상하지 못한 오류", e);
            return redirectToFrontend("fail", null, PaymentErrorCode.INVALID_PARAMETER.getMessage());
        }
    }

    @GetMapping("/payments/fail")
    public ResponseEntity<Void> paymentFail(
            @RequestParam String code,
            @RequestParam String message,
            @RequestParam(required = false) String orderId,
            @RequestParam(required = false) String shopOrderId) {
        // 화면 안내에만 쓴다. 누구나 만들 수 있는 주소라 이 값으로 상태를 바꾸지 않는다
        return redirectToFrontend("fail", resolveOrderId(shopOrderId, orderId), message);
    }

    /** shopOrderId가 없는 이전 결제창은 Toss 주문번호(order_{orderId}_{난수})에서 꺼낸다. */
    private String resolveOrderId(String shopOrderId, String tossOrderId) {
        if (shopOrderId != null && shopOrderId.matches("\\d+")) {
            return shopOrderId;
        }
        Matcher matcher = TOSS_ORDER_ID.matcher(tossOrderId == null ? "" : tossOrderId);
        return matcher.matches() ? matcher.group(1) : null;
    }

    private ResponseEntity<Void> redirectToFrontend(String status, String orderId, String reason) {
        UriComponentsBuilder redirect = UriComponentsBuilder
                .fromUriString(StringUtils.trimTrailingCharacter(frontendBaseUrl, '/'))
                .path("/checkout/result")
                .queryParam("status", status);
        if (orderId != null) {
            redirect.queryParam("orderId", orderId);
        }
        if (reason != null) {
            redirect.queryParam("reason", reason);
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(redirect.build().toUri())
                .build();
    }

    @PreAuthorize("hasAnyRole('ROLE_MANAGER', 'ROLE_ADMIN')")
    @GetMapping("/api/payments/all")
    public ApiResponse<Page<PaymentResponse.Get>> getAllPayments(Pageable pageable,
                                                                 @RequestParam(required = false) String userId,
                                                                 @RequestParam(required = false) String paymentKey,
                                                                 @RequestParam(required = false) String paymentId,
                                                                 @RequestParam(required = false) String orderId,
                                                                 @RequestParam(required = false) String state) {
        return ApiResponse.ok(paymentService.getAllPayments(pageable, userId, paymentKey, paymentId,
                orderId, state));
    }

}
