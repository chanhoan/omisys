package com.omisys.gateway.server.infrastructure.filter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;

import static org.assertj.core.api.Assertions.assertThat;

class PublicPathPolicyTest {

    @Test
    void productDetailPath_is_public() {
        var policy = new PublicPathPolicy(false);

        assertThat(policy.isPublic(HttpMethod.GET, "/api/products/detail/00000000-0000-0000-0000-000000000001"))
                .isTrue();
    }

    @Test
    void preordersSearchPath_is_public() {
        var policy = new PublicPathPolicy(false);

        assertThat(policy.isPublic(HttpMethod.GET, "/api/preorders/search?page=0&size=12")).isTrue();
    }

    @Test
    void eventsPath_is_public() {
        var policy = new PublicPathPolicy(false);

        assertThat(policy.isPublic(HttpMethod.GET, "/api/events")).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "GET, /api/events, true",
            "GET, /api/events/1, true",
            "POST, /api/events, false",
            "PATCH, /api/events/1, false",
            "DELETE, /api/events/1, false",
            "GET, /api/events/1/coupons, true",
            "POST, /api/events/1/coupons, false",
            "PATCH, /api/events/1/coupons, false",
            "DELETE, /api/events/1/coupons, false",
            "GET, /api/events/1/coupons/2, false",
            "GET, /api/coupons/event/1, false",
            "GET, /api/reviews, true",
            "GET, /api/reviews/summary, true",
            "POST, /api/reviews/summary, false",
            "GET, /api/reviews/me, false",
            "GET, /api/reviews/my, false",
            "POST, /api/reviews, false",
            "PATCH, /api/reviews/1, false",
            "DELETE, /api/reviews/1, false",
            "POST, /api/auth/sign-in, true"
    })
    void events_and_reviews_are_public_only_for_reads(String method, String path, boolean isPublic) {
        var policy = new PublicPathPolicy(false);

        assertThat(policy.isPublic(HttpMethod.valueOf(method), path)).isEqualTo(isPublic);
    }
}
