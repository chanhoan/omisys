package com.omisys.review.server.domain.repository;

import com.omisys.review.server.application.dto.RatingCount;
import com.omisys.review.server.application.dto.RatingSummary;
import com.omisys.review.server.domain.model.Review;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

public interface ReviewRepository {
    Review save(Review review);
    Optional<Review> findById(Long id);
    boolean existsByProductIdAndUserId(String productId, Long userId);
    Page<Review> findAllByProductId(String productId, Pageable pageable);
    List<Review> findAllByUserIdAndProductIds(Long userId, List<String> productIds);
    List<RatingCount> countByRating(String productId);
    RatingSummary findRatingSummary(String productId);
    void delete(Review review);
}
