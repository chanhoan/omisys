package com.omisys.promotion.server.infrastructure.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.omisys.promotion.server.domain.model.UserCoupon;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;

class UserCouponMappingTest {

    @Test
    @DisplayName("UserCoupon: (user_id, coupon_id) 유니크 제약이 이름과 함께 선언된다")
    void userCoupon_hasNamedUniqueConstraint() {
        assertThat(UserCoupon.class.getAnnotation(Table.class).uniqueConstraints())
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.name()).isEqualTo("uk_user_coupon_user_id_coupon_id");
                    assertThat(c.columnNames()).containsExactly("user_id", "coupon_id");
                });
    }

    @Test
    @DisplayName("findByUserIdAndCouponIdForUpdate: PESSIMISTIC_WRITE 잠금")
    void lockedFinder_usesPessimisticWrite() throws Exception {
        Lock lock = JpaUserCouponRepository.class
                .getMethod("findByUserIdAndCouponIdForUpdate", Long.class, Long.class)
                .getAnnotation(Lock.class);
        assertThat(lock).isNotNull();
        assertThat(lock.value()).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
    }
}
