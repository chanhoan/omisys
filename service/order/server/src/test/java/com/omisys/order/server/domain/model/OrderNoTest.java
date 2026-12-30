package com.omisys.order.server.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.omisys.order.server.domain.model.vo.OrderType;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OrderNoTest {

    private static final int ORDER_NO_MAX_LENGTH = 50;
    private static final int GENERATION_COUNT = 10_000;

    @ParameterizedTest
    @EnumSource(value = OrderType.class, names = {"STANDARD", "PREORDER", "RAFFLE"})
    @DisplayName("주문번호는 타입 접두사 + 시각 14자리 + 랜덤 12자리이고 DB 컬럼 길이 50자를 넘지 않는다")
    void generateOrderNo_hasPrefixTimestampAndTwelveRandomDigits(OrderType orderType) {
        // when
        String orderNo = Order.generateOrderNo(orderType);

        // then
        Pattern expected = Pattern.compile(orderType.getPrefix() + "\\d{26}");
        assertThat(orderNo).matches(expected);
        assertThat(orderNo.length()).isLessThanOrEqualTo(ORDER_NO_MAX_LENGTH);
    }

    @Test
    @DisplayName("연속으로 생성한 주문번호 1만 개에는 중복이 없다")
    void generateOrderNo_producesNoDuplicatesInBulk() {
        // given
        Set<String> orderNos = new HashSet<>();

        // when
        for (int i = 0; i < GENERATION_COUNT; i++) {
            orderNos.add(Order.generateOrderNo(OrderType.STANDARD));
        }

        // then
        assertThat(orderNos).hasSize(GENERATION_COUNT);
    }
}
