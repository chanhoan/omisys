package com.omisys.payment.server.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum PaymentErrorCode {
    INVALID_PARAMETER(HttpStatus.INTERNAL_SERVER_ERROR, "결제중 오류가 발생했습니다."),
    PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "결제 정보를 찾을 수 없습니다."),
    PAYMENT_NOT_PAYABLE(HttpStatus.CONFLICT, "이미 취소되었거나 결제할 수 없는 주문입니다."),
    PAYMENT_STATUS_UNKNOWN(HttpStatus.SERVICE_UNAVAILABLE, "결제 상태를 확인할 수 없습니다. 잠시 후 다시 시도해주세요."),
    ;

    private final HttpStatus status;
    private final String message;

    PaymentErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

}