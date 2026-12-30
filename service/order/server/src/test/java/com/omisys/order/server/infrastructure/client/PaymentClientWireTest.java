package com.omisys.order.server.infrastructure.client;

import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.sun.net.httpserver.HttpServer;
import feign.Feign;
import feign.FeignException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 환불 여부가 이 응답 하나로 결정되므로 실제 Feign 인코딩·디코딩으로 확인한다. */
class PaymentClientWireTest {

    private HttpServer server;
    private PaymentClient client;
    private int status = 200;
    private String body = "";
    private String requestedPath;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestedPath = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 0) {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
            }
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        HttpMessageConverters converters = new HttpMessageConverters();
        client = Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(new SpringEncoder(() -> converters))
                .decoder(new SpringDecoder(() -> converters))
                .target(PaymentClient.class, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    @DisplayName("취소·만료 결과 enum을 해석한다")
    void decodesResult() {
        body = "\"CANCELED\"";
        assertThat(client.cancelPayment(new PaymentInternalDto.Cancel(10L, "r"))).isEqualTo(SettleResult.CANCELED);

        body = "\"NOT_FOUND\"";
        assertThat(client.expirePayment(10L)).isEqualTo(SettleResult.NOT_FOUND);
        assertThat(requestedPath).isEqualTo("/internal/payments/10/expire");
    }

    @Test
    @DisplayName("결제창 재요청 응답을 해석한다")
    void decodesCheckout() {
        PaymentInternalDto.Create request = new PaymentInternalDto.Create(1L, 10L, "O-10", null, 100L);

        body = "{\"payable\":true,\"checkoutUrl\":\"https://toss/1\"}";
        assertThat(client.checkout(request).isPayable()).isTrue();
        assertThat(client.checkout(request).getCheckoutUrl()).isEqualTo("https://toss/1");
        assertThat(requestedPath).isEqualTo("/internal/payments/checkout");

        body = "{\"payable\":false,\"checkoutUrl\":null}";
        assertThat(client.checkout(request).isPayable()).isFalse();
    }

    @Test
    @DisplayName("이전 버전 payment의 빈 본문은 null, 200으로 온 오류 본문과 5xx는 예외가 된다")
    void legacyAndErrorResponses_areNotSuccess() {
        assertThat(client.cancelPayment(new PaymentInternalDto.Cancel(10L, "r"))).isNull();

        body = "{\"statusName\":\"결제중 오류가 발생했습니다.\",\"message\":\"INTERNAL_SERVER_ERROR\",\"data\":null}";
        assertThatThrownBy(() -> client.cancelPayment(new PaymentInternalDto.Cancel(10L, "r")))
                .isInstanceOf(FeignException.class);

        status = 503;
        assertThatThrownBy(() -> client.expirePayment(10L)).isInstanceOf(FeignException.class);
    }
}
