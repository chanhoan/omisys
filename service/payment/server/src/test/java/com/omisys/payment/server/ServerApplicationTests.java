package com.omisys.payment.server;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@Disabled("Config Server와 외부 의존성(DB·Redis·Kafka 등)이 필요해 단독 실행할 수 없다")
@SpringBootTest
class ServerApplicationTests {

    @Test
    void contextLoads() {
    }

}
