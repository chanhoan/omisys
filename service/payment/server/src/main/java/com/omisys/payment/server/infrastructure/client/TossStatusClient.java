package com.omisys.payment.server.infrastructure.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

@Slf4j
@Component
public class TossStatusClient {

    @Value("${TOSS_SECRET_KEY}")
    private String originalKey;

    @Value("${toss.base-url:https://api.tosspayments.com}/v1/payments")
    private String tossPaymentUrl;

    private final RestTemplate restTemplate;

    public TossStatusClient(RestTemplateBuilder restTemplateBuilder) {
        // 결제 행 잠금을 쥔 채 호출하므로 order의 Feign read-timeout(10s) 안에 결론을 낸다
        this.restTemplate = restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(3))
                .setReadTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * Toss가 확정한 답만 돌려준다. 답을 확정할 수 없으면 PAYMENT_STATUS_UNKNOWN을 던져
     * 결제된 주문이 미결제로 취소되는 일을 막는다.
     */
    public boolean isPaid(String paymentKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBasicAuth(originalKey, "");
        try {
            JsonNode body = restTemplate.exchange(tossPaymentUrl + "/" + paymentKey, HttpMethod.GET,
                    new HttpEntity<>(headers), JsonNode.class).getBody();
            String status = body == null ? "" : body.path("status").asText();
            switch (status) {
                case "DONE":
                    return true;
                case "READY", "EXPIRED", "ABORTED", "CANCELED":
                    return false;
                default:
                    // IN_PROGRESS는 응답을 못 받은 승인이 아직 처리 중일 수 있다. Toss가 곧 DONE이나 EXPIRED로 확정한다
                    log.warn("Toss 결제 상태를 확정할 수 없음: paymentKey={} status={}", paymentKey, status);
            }
        } catch (HttpClientErrorException.NotFound e) {
            if (e.getResponseBodyAsString().contains("\"NOT_FOUND_PAYMENT\"")) {
                return false;
            }
            log.warn("Toss 결제 조회 실패: paymentKey={}", paymentKey, e);
        } catch (RestClientException e) {
            log.warn("Toss 결제 조회 실패: paymentKey={}", paymentKey, e);
        }
        throw new PaymentException(PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);
    }
}
