package com.omisys.payment.server.infrastructure.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TossHttpClientConfigTest {

    private static final int CALLERS = 30;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();
    private HttpServer server;
    private String url;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), CALLERS);
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            inFlight.decrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        threads.shutdownNow();
    }

    @Test
    @DisplayName("결제사 호출은 DB 커넥션 풀 크기(30)만큼 동시에 나간다")
    void sendsRequestsConcurrently() {
        withBuilder(builder -> {
            RestTemplate restTemplate = builder.build();

            CompletableFuture.allOf(IntStream.range(0, CALLERS)
                    .mapToObj(i -> CompletableFuture.runAsync(() -> restTemplate.getForEntity(url, Void.class), threads))
                    .toArray(CompletableFuture[]::new)).join();

            assertThat(maxInFlight.get()).isGreaterThan(CALLERS / 2);
        });
    }

    @Test
    @DisplayName("빌더에 지정한 읽기 제한 시간은 그대로 지킨다")
    void keepsReadTimeout() {
        withBuilder(builder -> {
            RestTemplate restTemplate = builder.setReadTimeout(Duration.ofMillis(100)).build();

            assertThatThrownBy(() -> restTemplate.getForEntity(url, Void.class))
                    .isInstanceOf(ResourceAccessException.class);
        });
    }

    private void withBuilder(java.util.function.Consumer<RestTemplateBuilder> test) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RestTemplateAutoConfiguration.class))
                .withUserConfiguration(TossHttpClientConfig.class)
                .run(context -> test.accept(context.getBean(RestTemplateBuilder.class)));
    }
}
