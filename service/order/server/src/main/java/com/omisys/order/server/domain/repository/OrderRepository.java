package com.omisys.order.server.domain.repository;

import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.domain.model.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long>, OrderRepositoryCustom {

    boolean existsByOrderNo(String orderNo);

    boolean existsByUserIdAndTypeAndStateNotAndOrderProducts_ProductId(
            Long userId, OrderType type, OrderState state, String productId);

    @Query("SELECT o FROM Order o LEFT JOIN FETCH o.orderProducts WHERE o.orderId = :orderId")
    Optional<Order> findById(Long orderId);

    // 상태를 바꾸는 쪽은 모두 이 조회로 시작한다. 잠그지 않고 읽은 엔티티를 저장하면 취소된 주문이 되살아날 수 있다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.orderId = :orderId")
    Optional<Order> findByIdForUpdate(@Param("orderId") Long orderId);

    @Query("""
        SELECT o.orderId FROM Order o
        WHERE o.state = com.omisys.order.server.domain.model.vo.OrderState.PENDING_PAYMENT
          AND o.type IN (com.omisys.order.server.domain.model.vo.OrderType.STANDARD,
                         com.omisys.order.server.domain.model.vo.OrderType.PREORDER)
          AND o.createdAt < :createdBefore
          AND o.orderId > :afterId
        ORDER BY o.orderId
        """)
    List<Long> findUnpaidOrderIds(@Param("createdBefore") LocalDateTime createdBefore,
                                  @Param("afterId") Long afterId,
                                  Pageable pageable);

}
