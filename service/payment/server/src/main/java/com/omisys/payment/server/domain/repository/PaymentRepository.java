package com.omisys.payment.server.domain.repository;

import com.omisys.payment.server.domain.model.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long>, PaymentRepositoryCustom {

    Optional<Payment> findByOrderId(Long orderId);

    // order_id·payment_key에는 인덱스가 없어 그 조건으로 잠그면 InnoDB가 훑은 행을 모두 잠근다.
    // id를 먼저 찾고 기본키로 잠가 Toss 호출 동안 다른 결제를 막지 않는다
    default Optional<Payment> findByPaymentKeyForUpdate(String paymentKey) {
        return lockAll(findIdsByPaymentKey(paymentKey)).stream().findFirst();
    }

    // 과거 데이터에 주문당 결제 행이 여러 개일 수 있어 목록으로 받는다
    default List<Payment> findAllByOrderIdForUpdate(Long orderId) {
        return lockAll(findIdsByOrderId(orderId));
    }

    @Query("select p.paymentId from Payment p where p.paymentKey = :paymentKey")
    List<Long> findIdsByPaymentKey(@Param("paymentKey") String paymentKey);

    @Query("select p.paymentId from Payment p where p.orderId = :orderId")
    List<Long> findIdsByOrderId(@Param("orderId") Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.paymentId in :paymentIds order by p.paymentId")
    List<Payment> lockAll(@Param("paymentIds") List<Long> paymentIds);

    Optional<Payment> findByPaymentId(Long paymentId);

    @Query("select p.paymentKey from Payment p order by p.createdAt desc limit :limit")
    List<String> findLatestKeys(@Param("limit") int limit);
}
