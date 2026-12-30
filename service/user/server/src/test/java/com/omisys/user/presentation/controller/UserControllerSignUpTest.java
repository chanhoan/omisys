package com.omisys.user.presentation.controller;

import com.omisys.user.application.service.UserService;
import com.omisys.user.exception.UserControllerAdvice;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserControllerSignUpTest {

    @Test
    void invalidSignUp_isBadRequest() throws Exception {
        UserService userService = mock(UserService.class);

        MockMvcBuilders.standaloneSetup(new UserController(userService))
                .setControllerAdvice(new UserControllerAdvice())
                .build()
                .perform(post("/api/users/sign-up")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"A","password":"short","email":"nope","nickname":""}
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userService);
    }
}
