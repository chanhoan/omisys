package com.omisys.order.server.domain.repository;

import com.omisys.order.server.domain.model.PreOrderReservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PreOrderReservationRepository extends JpaRepository<PreOrderReservation, String> {

    Optional<PreOrderReservation> findByOrderId(Long orderId);
}
