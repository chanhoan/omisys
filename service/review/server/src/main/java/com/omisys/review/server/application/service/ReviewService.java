package com.omisys.review.server.application.service;

import com.omisys.review.server.application.dto.RatingCount;
import com.omisys.review.server.application.event.ReviewRatingChangedEvent;
import com.omisys.review.server.domain.model.Review;
import com.omisys.review.server.domain.repository.ReviewRepository;
import com.omisys.review.server.exception.ReviewErrorCode;
import com.omisys.review.server.exception.ReviewException;
import com.omisys.review.server.infrastructure.client.OrderClient;
import com.omisys.review.server.presentation.request.ReviewRequest;
import com.omisys.review.server.presentation.response.ReviewResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewService {

    private static final int MAX_PRODUCT_IDS = 100;
    private static final int MAX_PRODUCT_ID_LENGTH = 36;

    private final ReviewRepository reviewRepository;
    private final OrderClient orderClient;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public Long createReview(Long userId, ReviewRequest.Create request) {
        if (!orderClient.isPurchaseConfirmed(request.getOrderId(), userId)) {
            throw new ReviewException(ReviewErrorCode.ORDER_NOT_PURCHASE_CONFIRMED);
        }

        if (reviewRepository.existsByProductIdAndUserId(request.getProductId(), userId)) {
            throw new ReviewException(ReviewErrorCode.REVIEW_ALREADY_EXISTS);
        }

        Review review = reviewRepository.save(Review.create(userId, request));
        eventPublisher.publishEvent(new ReviewRatingChangedEvent(request.getProductId()));
        return review.getId();
    }

    @Transactional
    public void updateReview(Long userId, Long reviewId, ReviewRequest.Update request) {
        Review review = findReviewOrThrow(reviewId);
        review.validateOwner(userId);
        review.update(request);
        eventPublisher.publishEvent(new ReviewRatingChangedEvent(review.getProductId()));
    }

    @Transactional
    public void deleteReview(Long userId, Long reviewId) {
        Review review = findReviewOrThrow(reviewId);
        review.validateOwner(userId);
        String productId = review.getProductId();
        reviewRepository.delete(review);
        eventPublisher.publishEvent(new ReviewRatingChangedEvent(productId));
    }

    public Page<ReviewResponse.Summary> getReviews(String productId, Pageable pageable) {
        return reviewRepository.findAllByProductId(productId, pageable)
                .map(ReviewResponse.Summary::from);
    }

    /** 주문 상세가 리뷰 서비스에 묶이지 않도록, 화면이 주문 상품 ID를 모아 따로 묻는다. */
    public List<ReviewResponse.Mine> getMyReviews(Long userId, List<String> productIds) {
        if (productIds.isEmpty() || productIds.size() > MAX_PRODUCT_IDS) {
            throw new ReviewException(ReviewErrorCode.INVALID_PARAMETER);
        }
        return reviewRepository.findAllByUserIdAndProductIds(userId, productIds).stream()
                .map(ReviewResponse.Mine::from)
                .toList();
    }

    /** 평균은 상품에 반영하는 평점(ReviewRatingEventHandler)과 같이 소수 첫째 자리에서 반올림한다. */
    public ReviewResponse.Rating getRating(String productId) {
        if (productId.isBlank() || productId.length() > MAX_PRODUCT_ID_LENGTH) {
            throw new ReviewException(ReviewErrorCode.INVALID_PARAMETER);
        }
        Map<Integer, Long> ratingCounts = new TreeMap<>();
        for (int rating = 1; rating <= 5; rating++) {
            ratingCounts.put(rating, 0L);
        }
        long count = 0;
        long total = 0;
        for (RatingCount row : reviewRepository.countByRating(productId)) {
            ratingCounts.put(row.rating(), row.count());
            count += row.count();
            total += row.rating() * row.count();
        }
        return ReviewResponse.Rating.builder()
                .productId(productId)
                .reviewCount(count)
                .averageRating(count == 0 ? 0 : Math.round(total * 10.0 / count) / 10.0)
                .ratingCounts(ratingCounts)
                .build();
    }

    private Review findReviewOrThrow(Long reviewId) {
        return reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ReviewException(ReviewErrorCode.REVIEW_NOT_FOUND));
    }
}
