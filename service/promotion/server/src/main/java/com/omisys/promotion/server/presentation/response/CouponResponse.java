package com.omisys.promotion.server.presentation.response;

import com.omisys.promotion.server.domain.model.Coupon;
import com.omisys.promotion.server.domain.model.vo.CouponType;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

public class CouponResponse {

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Get {

        private Long couponId;
        private String name;
        private CouponType type;
        private String discountType;
        private BigDecimal discountValue;
        private BigDecimal minBuyPrice;
        private BigDecimal maxDiscountPrice;
        private Integer quantity;
        private Timestamp startDate;
        private Timestamp endDate;
        private String userTier;
        private Long eventId;

        public static Get of(Coupon coupon) {
            return Get.builder()
                    .couponId(coupon.getId())
                    .name(coupon.getName())
                    .type(coupon.getType())
                    .discountType(coupon.getDiscountType().name())
                    .discountValue(coupon.getDiscountValue())
                    .minBuyPrice(coupon.getMinBuyPrice())
                    .maxDiscountPrice(coupon.getMaxDiscountPrice())
                    .quantity(coupon.getQuantity())
                    .startDate(coupon.getStartDate())
                    .endDate(coupon.getEndDate())
                    .userTier(coupon.getUserTier())
                    .eventId(coupon.getEventId())
                    .build();
        }

    }

    /** 공개 이벤트 쿠폰 목록. 만료·시작 전 쿠폰도 포함하며 판단은 클라이언트가 날짜로 한다. */
    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class EventCoupon {

        private Long couponId;
        private String name;
        private String discountType;
        private BigDecimal discountValue;
        private BigDecimal minBuyPrice;
        private BigDecimal maxDiscountPrice;
        private Integer remainingQuantity;
        private Instant startDate;
        private Instant endDate;

        public static EventCoupon of(Coupon coupon) {
            return EventCoupon.builder()
                    .couponId(coupon.getId())
                    .name(coupon.getName())
                    .discountType(coupon.getDiscountType().name())
                    .discountValue(coupon.getDiscountValue())
                    .minBuyPrice(coupon.getMinBuyPrice())
                    .maxDiscountPrice(coupon.getMaxDiscountPrice())
                    .remainingQuantity(coupon.getQuantity())
                    .startDate(coupon.getStartDate().toInstant())
                    .endDate(coupon.getEndDate().toInstant())
                    .build();
        }

    }

}
