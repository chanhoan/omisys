package com.omisys.promotion.server.infrastructure.repository;

import com.omisys.promotion.server.domain.model.UserCoupon;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JpaUserCouponRepository extends JpaRepository<UserCoupon, Long> {

    Page<UserCoupon> findAllByUserId(Long userId, Pageable pageable);

    UserCoupon findByUserIdAndCouponId(Long userId, Long couponId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT uc FROM UserCoupon uc WHERE uc.userId = :userId AND uc.couponId = :couponId")
    UserCoupon findByUserIdAndCouponIdForUpdate(@Param("userId") Long userId, @Param("couponId") Long couponId);

    boolean existsByUserIdAndCouponId(Long userId, Long couponId);

}