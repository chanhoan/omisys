package com.omisys.order.server.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderMappingTest {

    @Test
    @DisplayName("Order: user_id 인덱스가 선언되고 마이그레이션 SQL과 이름·컬럼이 같다")
    void order_declaresUserIdIndexMatchingMigration() throws IOException {
        Index[] indexes = Order.class.getAnnotation(Table.class).indexes();
        assertThat(indexes)
                .extracting(Index::name, Index::columnList, Index::unique)
                .containsExactly(tuple("idx_p_order_user_id", "user_id", false));

        String sql = Files.readString(
                Path.of("../../../docs/migrations/order/20261230-order-user-index.sql"));
        assertThat(sql)
                .contains("index_name = '" + indexes[0].name() + "'")
                .contains("ADD INDEX " + indexes[0].name() + " (" + indexes[0].columnList() + ")");
    }
}
