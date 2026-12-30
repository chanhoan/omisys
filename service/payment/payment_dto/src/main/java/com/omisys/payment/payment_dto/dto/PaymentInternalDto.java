package com.omisys.payment.payment_dto.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

public class PaymentInternalDto {

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Created {

        private String checkoutUrl;

    }

    /** 결제창 재요청의 결과. 이미 결제됐거나 취소가 시작된 주문이면 payable이 false이고 checkoutUrl은 없다. */
    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Checkout {

        private boolean payable;
        private String checkoutUrl;

    }

    @Getter
    @Setter
    @AllArgsConstructor
    public static class Create {

        private Long userId;
        private Long orderId;
        private String orderName;
        private String email;
        private Long amount;

    }

    @Getter
    @Setter
    @AllArgsConstructor
    public static class Cancel {

        private Long orderId;
        private String cancelReason;

    }

    @Getter
    @Setter
    public static class Get {

        private Long paymentId;
        private Long orderId;
        private PaymentState state;
        private String orderName;
        private Long amount;
        private LocalDateTime createdAt;
        private List<PaymentHistoryDto> histories;

    }

    @Getter
    @Setter
    public static class PaymentHistoryDto {

        private Long amount;
        private PaymentState type;
        private String cancelReason;
        private LocalDateTime createdAt;

    }

    /** 결제 취소·만료 요청의 결과. 호출 실패는 이 값이 아니라 5xx로 알린다. */
    public enum SettleResult {
        /** 결제가 완료되어 있어 만료하지 않았다 */
        PAID,
        /** 환불했거나 이미 취소되어 있다. 결제됐던 적이 있을 수 있다 */
        CANCELED,
        /** 결제된 적 없는 세션을 닫았다 */
        UNPAID,
        /** 주문에 결제 정보가 없다 */
        NOT_FOUND
    }

    public enum PaymentState {
        PAYMENT, PENDING, FAILED, CANCEL, REFUND_PENDING, REFUND

    }

}
