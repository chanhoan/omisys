package com.omisys.order.server.presentation.request;

import com.omisys.order.order_dto.dto.OrderCreateRequest;
import com.omisys.order.order_dto.dto.OrderProductInfo;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCreateRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @ParameterizedTest
    @CsvSource({"0,true", "8000,true", "7999.5,false", "-1,false"})
    @DisplayName("포인트는 0 이상의 정수만 쓸 수 있다")
    void pointPrice_mustBeWholeNumber(String point, boolean valid) {
        OrderCreateRequest request = new OrderCreateRequest(
                "STANDARD", List.of(new OrderProductInfo("p-1", 1, null)), new BigDecimal(point), 1L);

        assertThat(validator.validate(request).isEmpty()).isEqualTo(valid);
    }
}
