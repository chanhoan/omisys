package com.omisys.payment.server.domain.model;

import com.omisys.payment.server.presentation.request.PaymentRequest;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Builder(access = AccessLevel.PRIVATE)
@Entity
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Table(name = "p_payment",
        indexes = {
                @Index(name = "idx_p_payment_payment_key", columnList = "payment_key"),
                @Index(name = "idx_p_payment_order_id", columnList = "order_id")
        })
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "payment_id")
    private Long paymentId;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "toss_order_id")
    private String tossOrderId;

    @Column(name = "order_name")
    private String orderName;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "state")
    @Enumerated(EnumType.STRING)
    private PaymentState state;

    @Column(name = "amount")
    private Long amount;

    @Column(name = "payment_key")
    private String paymentKey;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    public static Payment create(PaymentRequest.Create request, String tossOrderId) {
        return Payment.builder()
                .userId(request.getUserId())
                .orderId(request.getOrderId())
                .tossOrderId(tossOrderId)
                .orderName(request.getOrderName())
                .state(PaymentState.PENDING)
                .amount(request.getAmount())
                .createdAt(LocalDateTime.now())
                .build();
    }

}