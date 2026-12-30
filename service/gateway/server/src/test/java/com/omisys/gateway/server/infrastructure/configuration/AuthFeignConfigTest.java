package com.omisys.gateway.server.infrastructure.configuration;

import com.omisys.auth.server.auth_dto.jwt.JwtClaim;
import feign.Request;
import feign.Response;
import feign.codec.Decoder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuthFeignConfigTest {

    private final Decoder decoder = new AuthFeignConfig().feignDecoder();

    @Test
    @DisplayName("디코더는 응답마다 같은 메시지 변환기를 사용한다")
    void reusesMessageConverters() {
        // SpringDecoder 는 decode 할 때마다 이 팩토리의 getObject() 를 부른다.
        ObjectFactory<?> converters = (ObjectFactory<?>) ReflectionTestUtils.getField(decoder, "messageConverters");

        // 실패 메시지를 만들 때 변환기를 순회하지 않도록 동일성만 비교한다.
        assertThat(converters.getObject() == converters.getObject()).isTrue();
    }

    @Test
    @DisplayName("인증 응답을 JwtClaim 으로 읽는다")
    void decodesJwtClaim() throws Exception {
        Response response = Response.builder()
                .status(200)
                .headers(Map.of("Content-Type", List.of("application/json")))
                .request(Request.create(Request.HttpMethod.GET, "/internal/auth/verify", Map.of(), null,
                        StandardCharsets.UTF_8, null))
                .body("{\"userId\":7,\"username\":\"kim\",\"role\":\"ROLE_USER\"}", StandardCharsets.UTF_8)
                .build();

        JwtClaim claim = (JwtClaim) decoder.decode(response, JwtClaim.class);

        assertThat(claim.getUserId()).isEqualTo(7L);
        assertThat(claim.getUsername()).isEqualTo("kim");
        assertThat(claim.getRole()).isEqualTo("ROLE_USER");
    }
}
