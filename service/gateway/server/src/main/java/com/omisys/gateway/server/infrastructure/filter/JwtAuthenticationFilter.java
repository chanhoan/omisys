package com.omisys.gateway.server.infrastructure.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import com.omisys.gateway.server.application.AuthService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.cors.reactive.CorsUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static com.omisys.common.domain.jwt.JwtGlobalConstant.AUTHORIZATION;
import static com.omisys.common.domain.jwt.JwtGlobalConstant.BEARER_PREFIX;
import static com.omisys.common.domain.jwt.JwtGlobalConstant.X_USER_CLAIMS;

@Slf4j
@Component
@Order(-1)
public class JwtAuthenticationFilter implements GlobalFilter {

    private static final String ACCESS_TOKEN_COOKIE = "accessToken";

    private final AuthService authService;
    private final ObjectMapper objectMapper;
    private final PublicPathPolicy publicPathPolicy;

    public JwtAuthenticationFilter(
            @Lazy AuthService authService,
            ObjectMapper objectMapper,
            PublicPathPolicy publicPathPolicy) {
        this.authService = authService;
        this.objectMapper = objectMapper;
        this.publicPathPolicy = publicPathPolicy;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 클라이언트가 보낸 claims 는 public/preflight 경로에서도 하위 서비스에 닿으면 안 되므로 가장 먼저 지운다.
        exchange = exchange.mutate()
                .request(request -> request.headers(headers -> headers.remove(X_USER_CLAIMS)))
                .build();

        // Origin/Access-Control-Request-Method 헤더는 non-browser 클라이언트가 위조 가능하므로
        // 이 bypass는 게이트웨이 단독으로는 인증을 보장하지 않는다. 각 다운스트림 서비스가
        // X-User-Claims 헤더 부재 시 자체 SecurityConfig로 401/403을 반환하는 defense-in-depth에 의존한다.
        if (CorsUtils.isPreFlightRequest(exchange.getRequest())) {
            return chain.filter(exchange);
        }

        String path = exchange.getRequest().getURI().getPath();

        if (publicPathPolicy.isPublic(exchange.getRequest().getMethod(), path)) {
            return chain.filter(exchange);
        }

        Optional<String> token = extractToken(exchange);

        if (token.isEmpty()) {
            log.debug("인증 토큰 없음: path={}", path);
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        // 검증은 블로킹 Feign 호출이라 이벤트 루프에서 실행할 수 없다. onErrorResume 은 검증 실패만 받도록 chain 앞에 둔다.
        ServerWebExchange stripped = exchange;
        return Mono.fromCallable(() -> authenticate(stripped, token.get()))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(Exception.class, e -> {
                    log.warn("토큰 검증 실패: path={}, reason={}", path, e.getMessage());
                    stripped.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                    return stripped.getResponse().setComplete().then(Mono.empty());
                })
                .flatMap(chain::filter);
    }

    private ServerWebExchange authenticate(ServerWebExchange exchange, String token) {
        JwtClaim claims = authService.verifyToken(token);
        log.debug("토큰 검증 성공: userId={}", claims.getUserId());
        return addUserClaimsToHeaders(exchange, claims);
    }

    private Optional<String> extractToken(ServerWebExchange exchange) {
        // 1순위: Cookie에서 accessToken 추출 (브라우저 클라이언트)
        MultiValueMap<String, HttpCookie> cookies = exchange.getRequest().getCookies();
        HttpCookie accessTokenCookie = cookies.getFirst(ACCESS_TOKEN_COOKIE);
        if (accessTokenCookie != null && !accessTokenCookie.getValue().isBlank()) {
            return Optional.of(accessTokenCookie.getValue());
        }

        // 2순위: Authorization Bearer 헤더 (서비스 간 Feign 호출)
        String header = exchange.getRequest().getHeaders().getFirst(AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            return Optional.of(header.substring(BEARER_PREFIX.length()));
        }

        return Optional.empty();
    }

    private ServerWebExchange addUserClaimsToHeaders(ServerWebExchange exchange, JwtClaim claims) {
        try {
            String jsonClaims = objectMapper.writeValueAsString(claims);
            String encoded = URLEncoder.encode(jsonClaims, StandardCharsets.UTF_8);
            return exchange.mutate()
                    .request(exchange.getRequest().mutate()
                            .header(X_USER_CLAIMS, encoded)
                            .build())
                    .build();
        } catch (JsonProcessingException e) {
            log.error("JwtClaim 직렬화 실패: {}", e.getMessage());
            return exchange;
        }
    }
}
