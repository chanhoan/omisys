package com.omisys.auth.server.infrastructure.feign;

import com.omisys.auth.server.exception.AuthErrorCode;
import com.omisys.auth.server.exception.AuthException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UserErrorDecoderTest {

    @Test
    void notFound_isSignInFail() {
        assertThat(decode(404)).isEqualTo(AuthErrorCode.SIGN_IN_FAIL);
    }

    @Test
    void otherErrors_stayInternalServerError() {
        assertThat(decode(401)).isEqualTo(AuthErrorCode.INTERNAL_SERVER_ERROR);
        assertThat(decode(503)).isEqualTo(AuthErrorCode.INTERNAL_SERVER_ERROR);
    }

    private AuthErrorCode decode(int status) {
        Request request = Request.create(Request.HttpMethod.GET, "/internal/users", Map.of(), null, null, null);
        Response response = Response.builder().status(status).request(request).headers(Map.of()).build();
        return ((AuthException) new UserErrorDecoder().decode("UserClient", response)).getErrorCode();
    }
}
