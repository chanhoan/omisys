package com.omisys.product.domain.repository.jpa;

import com.omisys.product.domain.model.OrderStock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderStockRepository extends JpaRepository<OrderStock, String> {

    // Redisson 락이 lease 만료로 풀려도 한 요청만 복구하도록 상태 전이를 DB에서 원자적으로 판정한다
    @Modifying
    @Query("""
        UPDATE OrderStock s SET s.status = com.omisys.product.domain.model.OrderStockStatus.RESTORED
        WHERE s.orderNo = :orderNo
          AND s.status = com.omisys.product.domain.model.OrderStockStatus.DEDUCTED
        """)
    int markRestored(@Param("orderNo") String orderNo);
}
