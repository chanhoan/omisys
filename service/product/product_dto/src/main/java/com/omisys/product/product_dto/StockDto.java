package com.omisys.product.product_dto;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.Map;

public class StockDto {

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Reduce {

        private String orderNo;
        private Map<String, Integer> productQuantities;

    }

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Rollback {

        private String orderNo;
        private Map<String, Integer> productQuantities;
        /**
         * true: 커밋된 주문의 취소. 차감 기록이 없으면 기록 도입 전 주문이므로 전달된 수량을 복구한다.
         * false: 주문 생성 실패. 차감 기록이 없으면 차감되지 않은 것이므로 수량은 두고 늦은 차감만 막는다.
         */
        private boolean orderCommitted;

    }
}
