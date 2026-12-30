package com.omisys.auth.server.application.service;

import com.omisys.auth.server.infrastructure.repository.RefreshTokenRepository;
import com.omisys.auth.server.application.dto.AuthResponse;
import com.omisys.auth.server.exception.AuthErrorCode;
import com.omisys.auth.server.exception.AuthException;
import com.omisys.auth.server.infrastructure.properties.JwtProperties;
import com.omisys.auth.server.presentation.request.AuthRequest;
import com.omisys.user_dto.infrastructure.UserDto;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;

import static com.omisys.auth.server.domain.JwtConstant.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserService userService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private RefreshTokenService refreshTokenService;

    private static final String SECRET = "test-secret-key-test-secret-key-test-secret-key";

    private AuthService newAuthService() {
        JwtProperties props = new JwtProperties();
        props.setSecretKey(SECRET);
        props.setAccessTokenExpiresIn(60000);
        props.setRefreshTokenExpiresIn(604800000);
        return new AuthService(userService, props, passwordEncoder, refreshTokenService);
    }

    @Test
    @DisplayName("signIn 성공: matches 통과 → AT + RT 발급")
    void signIn_success() {
        // given
        AuthService authService = newAuthService();
        when(refreshTokenService.createRefreshToken(1L, "user1", "ROLE_USER")).thenReturn("refresh-token-value");

        UserDto userDto = mock(UserDto.class);
        when(userDto.getPassword()).thenReturn("ENCODED");
        when(userDto.getUserId()).thenReturn(1L);
        when(userDto.getUserName()).thenReturn("user1");
        when(userDto.getRole()).thenReturn("ROLE_USER");

        when(userService.getUserByUsername("user1")).thenReturn(userDto);
        when(passwordEncoder.matches("pw", "ENCODED")).thenReturn(true);

        // when
        AuthResponse.TokenPair response = authService.signIn(new AuthRequest.SignIn("user1", "pw"));

        // then
        assertThat(response.accessToken()).isNotBlank();
        assertThat(response.refreshToken()).isEqualTo("refresh-token-value");

        // AT 클레임 검증
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        Claims claims = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(response.accessToken()).getPayload();

        assertThat(claims.get(USER_ID)).isEqualTo(1);
        assertThat(claims.get(USER_NAME)).isEqualTo("user1");
        assertThat(claims.get(USER_ROLE)).isEqualTo("ROLE_USER");

        verify(refreshTokenService).createRefreshToken(1L, "user1", "ROLE_USER");
    }

    @Test
    @DisplayName("OAuth2 로그인 성공: email로 기존 유저 조회 후 AT + RT 발급")
    void signInByOAuth2Email_success() {
        AuthService authService = newAuthService();
        when(refreshTokenService.createRefreshToken(1L, "user1@example.com", "ROLE_USER"))
                .thenReturn("refresh-token-value");

        UserDto userDto = mock(UserDto.class);
        when(userDto.getUserId()).thenReturn(1L);
        when(userDto.getUserName()).thenReturn("user1@example.com");
        when(userDto.getRole()).thenReturn("ROLE_USER");

        when(userService.getUserByEmail("user1@example.com")).thenReturn(userDto);

        AuthResponse.TokenPair response = authService.signInByOAuth2Email("user1@example.com");

        assertThat(response.accessToken()).isNotBlank();
        assertThat(response.refreshToken()).isEqualTo("refresh-token-value");
        verify(refreshTokenService).createRefreshToken(1L, "user1@example.com", "ROLE_USER");
        verify(userService, never()).getUserByUsername("user1@example.com");
    }

    @Test
    @DisplayName("signIn 실패: user가 null이면 SIGN_IN_FAIL")
    void signIn_fail_user_null() {
        AuthService authService = newAuthService();
        when(userService.getUserByUsername("user1")).thenReturn(null);

        assertThatThrownBy(() -> authService.signIn(new AuthRequest.SignIn("user1", "pw")))
                .isInstanceOf(AuthException.class)
                .satisfies(ex -> assertThat(((AuthException) ex).getErrorCode())
                        .isEqualTo(AuthErrorCode.SIGN_IN_FAIL));
    }

    @Test
    @DisplayName("signIn 실패: password mismatch면 SIGN_IN_FAIL")
    void signIn_fail_password_mismatch() {
        AuthService authService = newAuthService();

        UserDto userDto = mock(UserDto.class);
        when(userDto.getPassword()).thenReturn("ENCODED");
        when(userService.getUserByUsername("user1")).thenReturn(userDto);
        when(passwordEncoder.matches("pw", "ENCODED")).thenReturn(false);

        assertThatThrownBy(() -> authService.signIn(new AuthRequest.SignIn("user1", "pw")))
                .isInstanceOf(AuthException.class)
                .satisfies(ex -> assertThat(((AuthException) ex).getErrorCode())
                        .isEqualTo(AuthErrorCode.SIGN_IN_FAIL));
    }

    @Test
    @DisplayName("refresh 성공: 유효한 RT → 새 AT + 새 RT 발급")
    void refresh_success() {
        // given
        AuthService authService = newAuthService();
        com.omisys.auth.server.domain.RefreshToken newRt =
                new com.omisys.auth.server.domain.RefreshToken("new-rt", 1L, "user1", "ROLE_USER", "fam-1");
        when(refreshTokenService.getRefreshToken("old-rt")).thenReturn(
                new com.omisys.auth.server.domain.RefreshToken("old-rt", 1L, "user1", "ROLE_USER", "fam-1"));
        when(refreshTokenService.rotateRefreshToken("old-rt")).thenReturn(newRt);
        UserDto current = user(1L, "ROLE_USER");
        when(userService.getUserByUsername("user1")).thenReturn(current);

        // when
        AuthResponse.TokenPair response = authService.refresh("old-rt");

        // then
        assertThat(response.accessToken()).isNotBlank();
        assertThat(response.refreshToken()).isEqualTo("new-rt");
        verify(refreshTokenService).rotateRefreshToken("old-rt");
    }

    @Test
    @DisplayName("signOut 성공: userId로 RT 전체 무효화")
    void signOut_success() {
        // given
        AuthService authService = newAuthService();

        // when
        authService.signOut(1L);

        // then
        verify(refreshTokenService).revokeAllByUserId(1L);
    }

    @Test
    @DisplayName("access token 만료는 설정한 밀리초 그대로다")
    void accessToken_expiresAfterConfiguredMillis() {
        UserDto userDto = user(1L, "ROLE_USER");
        when(userDto.getPassword()).thenReturn("ENCODED");
        when(userService.getUserByUsername("user1")).thenReturn(userDto);
        when(passwordEncoder.matches("pw", "ENCODED")).thenReturn(true);

        Claims claims = parse(newAuthService().signIn(new AuthRequest.SignIn("user1", "pw")).accessToken());

        assertThat(claims.getExpiration().getTime() - claims.getIssuedAt().getTime()).isEqualTo(60000L);
    }

    @Test
    @DisplayName("refresh 거부: 탈퇴한 사용자는 RT를 교체하지 않는다")
    void refresh_withdrawnUser_refused() {
        RefreshTokenRepository repository = repositoryWithToken();
        when(userService.getUserByUsername("user1"))
                .thenThrow(new AuthException(AuthErrorCode.SIGN_IN_FAIL));

        assertThatThrownBy(() -> newAuthService(repository).refresh("old-rt"))
                .isInstanceOf(AuthException.class);
        verify(repository, never()).atomicRotate(anyString(), any(), anyLong());
    }

    @Test
    @DisplayName("refresh 거부: 같은 아이디가 다른 계정을 가리키면 RT를 교체하지 않는다")
    void refresh_usernameResolvesToAnotherAccount_refused() {
        RefreshTokenRepository repository = repositoryWithToken();
        UserDto other = mock(UserDto.class);
        when(other.getUserId()).thenReturn(2L);
        when(userService.getUserByUsername("user1")).thenReturn(other);

        assertThatThrownBy(() -> newAuthService(repository).refresh("old-rt"))
                .isInstanceOf(AuthException.class);
        verify(repository, never()).atomicRotate(anyString(), any(), anyLong());
    }

    @Test
    @DisplayName("refresh: 바뀐 권한이 새 AT에 반영된다")
    void refresh_picksUpRoleChange() {
        RefreshTokenRepository repository = repositoryWithToken();
        when(repository.atomicRotate(eq("old-rt"), any(), anyLong())).thenReturn(true);
        UserDto current = user(1L, "ROLE_ADMIN");
        when(userService.getUserByUsername("user1")).thenReturn(current);

        String accessToken = newAuthService(repository).refresh("old-rt").accessToken();

        assertThat(parse(accessToken).get(USER_ROLE)).isEqualTo("ROLE_ADMIN");
    }

    private AuthService newAuthService(RefreshTokenRepository repository) {
        JwtProperties props = new JwtProperties();
        props.setSecretKey(SECRET);
        props.setAccessTokenExpiresIn(60000);
        return new AuthService(userService, props, passwordEncoder,
                new RefreshTokenService(repository, 100L));
    }

    private RefreshTokenRepository repositoryWithToken() {
        RefreshTokenRepository repository = mock(RefreshTokenRepository.class);
        when(repository.findByTokenValue("old-rt")).thenReturn(java.util.Optional.of(
                new com.omisys.auth.server.domain.RefreshToken("old-rt", 1L, "user1", "ROLE_USER", "fam-1")));
        return repository;
    }

    private static UserDto user(Long userId, String role) {
        UserDto userDto = mock(UserDto.class);
        when(userDto.getUserId()).thenReturn(userId);
        when(userDto.getUserName()).thenReturn("user1");
        when(userDto.getRole()).thenReturn(role);
        return userDto;
    }

    private static Claims parse(String token) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }
}
