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

    List<Payment> findAllByOrderId(Long orderId);

    // order_id·payment_key 조회는 인덱스를 타지만, 잠글 때는 id를 먼저 찾아 기본키로만 잠근다.
    // Toss 호출 동안 잠금이 유지되므로, 보조 인덱스 레코드·간격(REPEATABLE READ)이나
    // 인덱스를 타지 않을 때 훑은 행까지 잠겨 다른 결제를 막는 일이 없게 한다
    default Optional<Payment> findByPaymentKeyForUpdate(String paymentKey) {
        return lockAll(findIdsByPaymentKey(paymentKey)).stream().findFirst();
    }

    /**
     * 결제창을 다시 열면 주문당 결제 행이 여러 개가 된다. READ_COMMITTED 트랜잭션에서 호출해야 한다.
     * 잠금을 기다리는 동안 앞선 요청이 추가한 행까지 보려고, 잠근 뒤 id를 다시 찾는다.
     */
    default List<Payment> findAllByOrderIdForUpdate(Long orderId) {
        List<Long> ids = findIdsByOrderId(orderId);
        if (ids.isEmpty()) {
            return List.of();
        }
        lockAll(ids);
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
