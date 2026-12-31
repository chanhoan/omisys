package com.omisys.review.server.infrastructure.repository;

import com.omisys.review.server.application.dto.RatingCount;
import com.omisys.review.server.application.dto.RatingSummary;
import com.omisys.review.server.domain.model.Review;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface JpaReviewRepository extends JpaRepository<Review, Long> {
    boolean existsByProductIdAndUserId(String productId, Long userId);
    Page<Review> findAllByProductId(String productId, Pageable pageable);
    List<Review> findAllByUserIdAndProductIdIn(Long userId, List<String> productIds);

    @Query("SELECT new com.omisys.review.server.application.dto.RatingCount(r.rating, COUNT(r)) " +
           "FROM Review r WHERE r.productId = :productId GROUP BY r.rating")
    List<RatingCount> countByRating(@Param("productId") String productId);

    @Query("SELECT new com.omisys.review.server.application.dto.RatingSummary(COUNT(r), COALESCE(SUM(r.rating), 0)) " +
           "FROM Review r WHERE r.productId = :productId")
    RatingSummary findRatingSummary(@Param("productId") String productId);
}
