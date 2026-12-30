package com.omisys.promotion.server.presentation.response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** Boot 의 JacksonAutoConfiguration 으로 만든 ObjectMapper 를 쓴다. 앱 전체 컨텍스트(JPA·Feign)는 띄우지 않는다. */
class CouponResponseJsonTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class));

    @Test
    @DisplayName("이벤트 쿠폰 응답: 날짜는 Instant 문자열(Z)로 직렬화되고 필드는 정확히 9개다")
    void eventCoupon_serialises_instant_dates_and_exact_fields() {
        CouponResponse.EventCoupon response = CouponResponse.EventCoupon.builder()
                .couponId(10L)
                .name("봄 쿠폰")
                .discountType("PRICE")
                .discountValue(BigDecimal.valueOf(1000))
                .minBuyPrice(BigDecimal.valueOf(5000))
                .maxDiscountPrice(BigDecimal.valueOf(1000))
                .remainingQuantity(7)
                .startDate(Instant.parse("2026-12-30T01:00:00Z"))
                .endDate(Instant.parse("2026-12-31T01:00:00Z"))
                .build();

        contextRunner.run(context -> {
            ObjectMapper objectMapper = context.getBean(ObjectMapper.class);

            JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));

            assertThat(json.get("startDate").isTextual()).isTrue();
            assertThat(json.get("startDate").asText()).isEqualTo("2026-12-30T01:00:00Z");
            assertThat(json.get("endDate").asText()).isEqualTo("2026-12-31T01:00:00Z");

            List<String> fieldNames = new ArrayList<>();
            json.fieldNames().forEachRemaining(fieldNames::add);
            assertThat(fieldNames).containsExactlyInAnyOrder(
                    "couponId", "name", "discountType", "discountValue", "minBuyPrice",
                    "maxDiscountPrice", "remainingQuantity", "startDate", "endDate");
        });
    }
}
