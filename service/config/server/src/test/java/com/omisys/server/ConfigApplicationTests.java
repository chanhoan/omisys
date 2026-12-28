package com.omisys.server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"GIT_NAME=test", "GIT_TOKEN=test", "spring.cloud.config.server.git.clone-on-start=false"})
class ConfigApplicationTests {

	@Test
	void contextLoads() {
	}

}
