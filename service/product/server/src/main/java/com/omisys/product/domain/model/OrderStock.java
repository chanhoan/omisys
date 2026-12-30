package com.omisys.product.domain.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 주문번호별 재고 처리 기록. 재고 변경과 같은 트랜잭션에서 저장해 차감·복구를 한 번씩만 적용한다. */
@Entity
@Table(name = "P_ORDER_STOCK")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class OrderStock {

    @Id
    @Column(length = 50)
    private String orderNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStockStatus status;
}
