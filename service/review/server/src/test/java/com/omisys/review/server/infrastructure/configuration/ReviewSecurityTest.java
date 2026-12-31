package com.omisys.review.server.infrastructure.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** 실제 SecurityConfig 필터 체인. 핸들러가 없으므로 404 는 보안을 통과했다는 뜻이다. */
class ReviewSecurityTest {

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
    @CsvSource({
            "GET, /api/reviews, true",
            "GET, /api/reviews/summary, true",
            "POST, /api/reviews/summary, false",
            "GET, /api/reviews/1, false",
            "GET, /api/reviews/me, false",
            "POST, /api/reviews, false",
            "PATCH, /api/reviews/1, false",
            "DELETE, /api/reviews/1, false"
    })
    void reviews_are_open_only_for_reads(String method, String path, boolean open) throws Exception {
        int status = mockMvc.perform(request(HttpMethod.valueOf(method), path)).andReturn().getResponse().getStatus();

        assertThat(status == 404).isEqualTo(open);
    }
}
