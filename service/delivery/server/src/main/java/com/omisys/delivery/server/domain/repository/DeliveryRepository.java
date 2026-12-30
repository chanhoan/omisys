package com.omisys.delivery.server.domain.repository;

import com.omisys.delivery.server.domain.model.Delivery;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface DeliveryRepository extends JpaRepository<Delivery, Long>, DeliveryRepositoryCustom {
    Optional<Delivery> findByOrderId(Long orderId);
    boolean existsByOrderId(Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Delivery d WHERE d.deliveryId = :deliveryId")
    Optional<Delivery> findByIdForUpdate(@Param("deliveryId") Long deliveryId);

    @Query("SELECT d.deliveryId FROM Delivery d WHERE d.orderId = :orderId")
    Optional<Long> findIdByOrderId(@Param("orderId") Long orderId);
}
