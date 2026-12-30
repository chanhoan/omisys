package com.omisys.gateway.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import com.omisys.gateway.server.application.UserQueueService;
import com.omisys.gateway.server.infrastructure.feign.AuthClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** 게이트웨이를 실제로 띄우고, 하위 서비스(stub)가 받은 X-User-Claims 를 확인한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // application.yml 의 configserver: import 는 덮어쓸 수 없어 파일 자체를 읽지 않는다.
        "spring.config.name=gateway-e2e",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "spring.cloud.gateway.discovery.locator.enabled=false",
        "spring.main.web-application-type=reactive",
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=1",
        "MAX_ACTIVE_USERS=10",
        "management.tracing.enabled=false"
})
class GatewayClaimsHeaderE2ETest {

    /** 경로 -> stub 이 받은 X-User-Claims 값 (헤더가 없으면 빈 목록) */
    private static final Map<String, List<String>> RECEIVED = new ConcurrentHashMap<>();
    private static final HttpServer STUB = startStub();

    @MockBean RedissonClient redissonClient;
    @MockBean UserQueueService userQueueService;
    @MockBean AuthClient authClient;

    @LocalServerPort int port;

    @DynamicPropertySource
    static void route(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.gateway.routes[0].id", () -> "stub");
        registry.add("spring.cloud.gateway.routes[0].uri",
                () -> "http://localhost:" + STUB.getAddress().getPort());
        registry.add("spring.cloud.gateway.routes[0].predicates[0]", () -> "Path=/**");
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @BeforeEach
    void setUp() {
        RECEIVED.clear();
        when(userQueueService.isAllowed("1")).thenReturn(Mono.just(true));
    }

    @Test
    void publicPath_stub은_위조헤더를_받지_않는다() throws Exception {
        for (String path : List.of("/api/events", "/api/auth/sign-out")) {
            send(path.equals("/api/events") ? "GET" : "POST", path, "X-User-Claims", "forged");

            assertThat(RECEIVED).containsEntry(path, List.of());
        }
    }

    @Test
    void preflight_는_게이트웨이가_응답하고_stub에_도달하지_않는다() throws Exception {
        for (String path : List.of("/api/events", "/api/orders")) {
            send("OPTIONS", path, "Origin", "http://evil.example",
                    "Access-Control-Request-Method", "GET", "X-User-Claims", claims(99L));
        }

        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void 대소문자가_다른_위조헤더도_제거된다() throws Exception {
        send("GET", "/api/events", "x-user-claims", "forged", "X-USER-CLAIMS", "forged2");

        assertThat(RECEIVED).containsEntry("/api/events", List.of());
    }

    @Test
    void 이벤트와_리뷰는_토큰_없이_조회만_된다() throws Exception {
        assertThat(send("GET", "/api/reviews?productId=1", "Accept", "*/*")).isEqualTo(200);
        assertThat(send("GET", "/api/events/1", "Accept", "*/*")).isEqualTo(200);

        RECEIVED.clear();
        for (String path : List.of("/api/reviews", "/api/events")) {
            assertThat(send("POST", path, "Accept", "*/*")).isEqualTo(401);
            assertThat(send("PATCH", path + "/1", "Accept", "*/*")).isEqualTo(401);
            assertThat(send("DELETE", path + "/1", "Accept", "*/*")).isEqualTo(401);
        }
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void protectedPath_stub은_검증된_claims_하나만_받는다() throws Exception {
        when(authClient.verifyToken("valid")).thenReturn(new JwtClaim(1L, "chanhoan", "ROLE_USER"));

        int status = send("GET", "/api/orders", "Authorization", "Bearer valid",
                "x-user-claims", claims(99L), "X-User-Claims", "forged");

        assertThat(status).isEqualTo(200);
        assertThat(RECEIVED).containsEntry("/api/orders", List.of(claims(1L)));
    }

    private static String claims(Long userId) throws IOException {
        return URLEncoder.encode(new ObjectMapper().writeValueAsString(
                new JwtClaim(userId, "chanhoan", "ROLE_USER")), StandardCharsets.UTF_8);
    }

    private int send(String method, String path, String... headers) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .headers(headers)
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                RECEIVED.put(exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getOrDefault("X-User-Claims", List.of()));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
