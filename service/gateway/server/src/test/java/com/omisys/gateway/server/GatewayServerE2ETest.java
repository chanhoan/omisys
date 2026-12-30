package com.omisys.gateway.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import com.omisys.gateway.server.application.UserQueueService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.web.embedded.netty.NettyWebServer;
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import reactor.netty.resources.LoopResources;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 운영과 같은 서버(Netty)에서 토큰 검증을 실제 Feign + LoadBalancer 로 호출한다.
 *
 * <p>LoadBalancer 는 내부에서 Mono.block() 을 쓰고, 이벤트 루프 스레드에서는 block() 이 예외를 던진다.
 * 검증 호출을 다른 스레드로 넘기지 않으면 유효한 토큰도 전부 401 이 된다. AuthClient 를 mock 으로
 * 바꾸면 이 경로를 지나지 않아 드러나지 않는다.
 */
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
        "management.tracing.enabled=false",
        "spring.cloud.gateway.routes[0].id=backend",
        "spring.cloud.gateway.routes[0].uri=lb://backend",
        "spring.cloud.gateway.routes[0].predicates[0]=Path=/**"
})
class GatewayServerE2ETest {

    private static final Map<String, List<String>> RECEIVED_CLAIMS = new ConcurrentHashMap<>();
    private static final ExecutorService STUB_THREADS = Executors.newCachedThreadPool();
    private static final HttpServer AUTH = startStub(GatewayServerE2ETest::verifyToken);
    private static final HttpServer BACKEND = startStub(GatewayServerE2ETest::respondFromBackend);
    /** 이벤트 루프마다 느린 인증 요청이 둘씩 걸리게 한다. */
    private static final int SLOW_REQUESTS = LoopResources.DEFAULT_IO_WORKER_COUNT * 2;

    private static final CountDownLatch slowArrived = new CountDownLatch(SLOW_REQUESTS);
    private static final CountDownLatch slowRelease = new CountDownLatch(1);

    @MockBean RedissonClient redissonClient;
    @MockBean UserQueueService userQueueService;

    @Autowired ReactiveWebServerApplicationContext context;

    @DynamicPropertySource
    static void instances(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.auth[0].uri", () -> uri(AUTH));
        registry.add("spring.cloud.discovery.client.simple.instances.backend[0].uri", () -> uri(BACKEND));
    }

    @AfterAll
    static void stopStubs() {
        AUTH.stop(0);
        BACKEND.stop(0);
        STUB_THREADS.shutdownNow();
    }

    @BeforeEach
    void setUp() {
        RECEIVED_CLAIMS.clear();
        when(userQueueService.isAllowed(anyString())).thenReturn(Mono.just(true));
    }

    @Test
    void 내장_서버는_Netty_다() {
        assertThat(context.getWebServer()).isInstanceOf(NettyWebServer.class);
    }

    @Test
    void 유효한_토큰이면_검증된_claims_만_하위_서비스에_전달된다() throws Exception {
        assertThat(get("/api/orders", "Authorization", "Bearer valid", "X-User-Claims", "forged")).isEqualTo(200);

        assertThat(RECEIVED_CLAIMS).containsEntry("/api/orders", List.of(URLEncoder.encode(
                new ObjectMapper().writeValueAsString(new JwtClaim(1L, "chanhoan", "ROLE_USER")),
                StandardCharsets.UTF_8)));
    }

    @Test
    void 토큰이_유효하지_않거나_인증_서비스가_응답하지_않으면_401_이다() throws Exception {
        for (String token : List.of("invalid", "auth-error", "auth-down", "auth-empty")) {
            assertThat(get("/api/orders", "Authorization", "Bearer " + token)).as(token).isEqualTo(401);
        }
        assertThat(RECEIVED_CLAIMS).isEmpty();
    }

    @Test
    void 하위_서비스의_실패는_401_로_바뀌지_않는다() throws Exception {
        assertThat(get("/api/orders/status/500", "Authorization", "Bearer valid")).isEqualTo(500);
        assertThat(get("/api/orders/disconnect", "Authorization", "Bearer valid")).isEqualTo(500);
    }

    @Test
    void 인증_응답이_느려도_공개_요청은_막히지_않는다() throws Exception {
        List<CompletableFuture<HttpResponse<Void>>> slow = IntStream.range(0, SLOW_REQUESTS)
                .mapToObj(i -> newClient().sendAsync(request("/api/orders", "Authorization", "Bearer slow"),
                        HttpResponse.BodyHandlers.discarding()))
                .toList();
        try {
            assertThat(slowArrived.await(10, TimeUnit.SECONDS)).isTrue();

            for (int i = 0; i < SLOW_REQUESTS; i++) {
                assertThat(get("/api/events", "Accept", "*/*")).isEqualTo(200);
            }
            assertThat(slow).noneMatch(CompletableFuture::isDone);
        } finally {
            slowRelease.countDown();
        }

        for (CompletableFuture<HttpResponse<Void>> response : slow) {
            assertThat(response.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
    }

    private int get(String path, String... headers) throws Exception {
        return newClient().send(request(path, headers), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private HttpRequest request(String path, String... headers) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + context.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(20))
                .headers(headers)
                .build();
    }

    /** 요청마다 새 연결을 맺어 이벤트 루프에 고르게 나뉘게 한다. */
    private static HttpClient newClient() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    private static void verifyToken(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("Authorization");
        switch (token) {
            case "slow" -> {
                slowArrived.countDown();
                awaitRelease();
                respondWithClaims(exchange);
            }
            case "valid" -> respondWithClaims(exchange);
            case "auth-empty" -> exchange.sendResponseHeaders(200, -1);
            case "auth-error" -> exchange.sendResponseHeaders(500, -1);
            case "auth-down" -> { /* 응답 없이 연결을 끊는다 */ }
            default -> exchange.sendResponseHeaders(401, -1);
        }
    }

    private static void respondWithClaims(HttpExchange exchange) throws IOException {
        byte[] body = "{\"userId\":1,\"username\":\"chanhoan\",\"role\":\"ROLE_USER\"}"
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private static void awaitRelease() {
        try {
            slowRelease.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void respondFromBackend(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        RECEIVED_CLAIMS.put(path, exchange.getRequestHeaders().getOrDefault("X-User-Claims", List.of()));
        if (!path.endsWith("/disconnect")) {
            exchange.sendResponseHeaders(path.endsWith("/500") ? 500 : 200, -1);
        }
    }

    private static String uri(HttpServer server) {
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static HttpServer startStub(HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    handler.handle(exchange);
                }
            });
            server.setExecutor(STUB_THREADS);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
