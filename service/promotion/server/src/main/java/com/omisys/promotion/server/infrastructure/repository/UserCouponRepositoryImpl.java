package com.omisys.promotion.server.infrastructure.repository;

import com.omisys.promotion.server.domain.model.UserCoupon;
import com.omisys.promotion.server.domain.repository.UserCouponRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class UserCouponRepositoryImpl implements UserCouponRepository {

    private final JpaUserCouponRepository jpaUserCouponRepository;

    @Override
    public UserCoupon save(UserCoupon userCoupon) {
        return jpaUserCouponRepository.save(userCoupon);
    }

    @Override
    public Page<UserCoupon> findByUserId(Long userId, Pageable pageable) {
        return jpaUserCouponRepository.findAllByUserId(userId, pageable);
    }

    @Override
    public UserCoupon findByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaUserCouponRepository.findByUserIdAndCouponId(userId, couponId);
    }

    @Override
    public UserCoupon findByUserIdAndCouponIdForUpdate(Long userId, Long couponId) {
        return jpaUserCouponRepository.findByUserIdAndCouponIdForUpdate(userId, couponId);
    }

    @Override
    public boolean existsByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaUserCouponRepository.existsByUserIdAndCouponId(userId, couponId);
    }

}
