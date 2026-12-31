package com.omisys.review.server.presentation.response;

import com.omisys.review.server.domain.model.Review;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.Map;

public class ReviewResponse {

    @Getter
    @Builder
    public static class Rating {
        private String productId;
        private long reviewCount;
        private double averageRating;
        private Map<Integer, Long> ratingCounts;
    }

    @Getter
    @Builder
    public static class Mine {
        private String productId;
        private Long reviewId;
        private Integer rating;

        public static Mine from(Review review) {
            return Mine.builder()
                    .productId(review.getProductId())
                    .reviewId(review.getId())
                    .rating(review.getRating())
                    .build();
        }
    }

    @Getter
    @Builder
    public static class Summary {
        private Long reviewId;
        private Long userId;
        private Integer rating;
        private String content;
        private LocalDateTime createdAt;

        public static Summary from(Review review) {
            return Summary.builder()
                    .reviewId(review.getId())
                    .userId(review.getUserId())
                    .rating(review.getRating())
                    .content(review.getContent())
                    .createdAt(review.getCreatedAt())
                    .build();
        }
    }
}
