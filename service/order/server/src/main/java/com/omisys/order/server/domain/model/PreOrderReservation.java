package com.omisys.order.server.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 처리한 사전예약 기록. 예약 하나는 주문 하나를 만들거나, 주문 없이 슬롯을 돌려주거나 둘 중 한 번만 끝난다. */
@Entity
@Table(name = "P_PREORDER_RESERVATION",
        uniqueConstraints = @UniqueConstraint(columnNames = "order_id", name = "UK_PREORDER_RESERVATION_ORDER"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PreOrderReservation {

    @Id
    @Column(length = 36)
    private String reservationId;

    @Column(nullable = false)
    private Long preOrderId;

    @Column(nullable = false)
    private Long userId;

    /** 주문을 만들지 못한 예약이면 null이다. */
    @Setter
    @Column(name = "order_id")
    private Long orderId;

    public PreOrderReservation(String reservationId, Long preOrderId, Long userId) {
        this.reservationId = reservationId;
        this.preOrderId = preOrderId;
        this.userId = userId;
    }
}
