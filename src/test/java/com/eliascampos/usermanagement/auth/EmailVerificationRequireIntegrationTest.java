package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import com.eliascampos.usermanagement.user.UserRole;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.security.email-verification.require=true",
        "app.security.email-verification.delivery=none",
        "app.security.single-session=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EmailVerificationRequireIntegrationTest {

    private static final String PASSWORD = "senha12345";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private LoginRateLimiter loginRateLimiter;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        loginRateLimiter.clear();
    }

    @Test
    void loginRequiresVerifiedEmailWhenRequireIsTrue() throws Exception {
        User user = new User("Maria Silva", "maria@email.com", UserRole.USER,
                passwordEncoder.encode(PASSWORD));
        userRepository.save(user);

        postLogin("maria@email.com", PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        user = userRepository.findByEmail("maria@email.com").orElseThrow();
        user.verifyEmail();
        userRepository.save(user);

        postLogin("maria@email.com", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    void invalidCredentialsStillReturnUnauthorized() throws Exception {
        User user = new User("Maria Silva", "maria@email.com", UserRole.USER,
                passwordEncoder.encode(PASSWORD));
        user.verifyEmail();
        userRepository.save(user);

        postLogin("maria@email.com", "senha-errada")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    private ResultActions postLogin(String email, String password) throws Exception {
        String json = objectMapper.writeValueAsString(Map.of("email", email, "password", password));
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }
}
