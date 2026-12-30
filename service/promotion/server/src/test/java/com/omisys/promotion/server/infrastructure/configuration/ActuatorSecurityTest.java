package com.omisys.promotion.server.infrastructure.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** 실제 SecurityConfig 필터 체인. 핸들러가 없으므로 404 는 보안을 통과했다는 뜻이다. */
class ActuatorSecurityTest {

    @Configuration
    @EnableWebMvc
    static class WebMvc {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebMvc.class, SecurityConfig.class);
        context.refresh();
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/actuator/prometheus"})
    void health_and_prometheus_are_open(String path) throws Exception {
        assertThat(status(path)).isEqualTo(404);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/env", "/actuator/health/db", "/api/coupons"})
    void everything_else_still_requires_authentication(String path) throws Exception {
        assertThat(status(path)).isIn(401, 403);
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
            "DELETE, /api/events/1/coupons, false"
    })
    void events_are_open_only_for_reads(String method, String path, boolean open) throws Exception {
        int status = mockMvc.perform(request(HttpMethod.valueOf(method), path)).andReturn().getResponse().getStatus();

        assertThat(status == 404).isEqualTo(open);
    }

    private int status(String path) throws Exception {
        return mockMvc.perform(get(path)).andReturn().getResponse().getStatus();
    }
}
