package com.omisys.payment.server.exception;

import com.omisys.common.domain.exception.BusinessException;
import lombok.Getter;

@Getter
public class PaymentException extends BusinessException {

    private final PaymentErrorCode errorCode;

    public PaymentException(PaymentErrorCode errorCode) {
        super(errorCode.getStatus().name(), errorCode.getMessage());
        this.errorCode = errorCode;
    }

}
