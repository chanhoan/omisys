package com.omisys.user.presentation.controller;

import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import com.omisys.user.application.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class UserControllerMyInfoRoleTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_USER", "ROLE_MANAGER", "ROLE_ADMIN"})
    @DisplayName("내 정보는 회원, 매니저, 관리자 모두 조회한다. 관리자 화면이 이 응답의 역할로 접근을 판단한다")
    void everyRoleCanReadOwnInfo(String role) {
        assertThatCode(() -> getMyPageAs(role)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("알 수 없는 역할은 내 정보를 조회할 수 없다")
    void unknownRoleIsDenied() {
        assertThatThrownBy(() -> getMyPageAs("ROLE_UNKNOWN")).isInstanceOf(AccessDeniedException.class);
    }

    private void getMyPageAs(String role) {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user", null, role));
            context.getBean(UserController.class).getMyPage(new JwtClaim(1L, "user", role));
        }
    }

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean
        UserController userController() {
            return new UserController(mock(UserService.class));
        }
    }
}
