package com.omisys.payment.server.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentMappingTest {

    @Test
    @DisplayName("Payment: 조회 인덱스가 선언되고 마이그레이션 SQL과 이름·컬럼이 같다")
    void payment_declaresLookupIndexesMatchingMigration() throws IOException {
        Index[] indexes = Payment.class.getAnnotation(Table.class).indexes();
        assertThat(indexes)
                .extracting(Index::name, Index::columnList, Index::unique)
                .containsExactlyInAnyOrder(
                        tuple("idx_p_payment_payment_key", "payment_key", false),
                        tuple("idx_p_payment_order_id", "order_id", false));

        String sql = Files.readString(
                Path.of("../../../docs/migrations/payment/20261230-payment-lookup-indexes.sql"));
        for (Index index : indexes) {
            assertThat(sql)
                    .contains("index_name = '" + index.name() + "'")
                    .contains("ADD INDEX " + index.name() + " (" + index.columnList() + ")");
        }
    }
}
