package com.omisys.promotion.server.domain.repository;

import com.omisys.promotion.server.domain.model.UserCoupon;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

@Repository
public interface UserCouponRepository {

    UserCoupon save(UserCoupon userCoupon);

    Page<UserCoupon> findByUserId(Long userId, Pageable pageable);

    UserCoupon findByUserIdAndCouponId(Long userId, Long couponId);

    UserCoupon findByUserIdAndCouponIdForUpdate(Long userId, Long couponId);

    boolean existsByUserIdAndCouponId(Long userId, Long couponId);

}
