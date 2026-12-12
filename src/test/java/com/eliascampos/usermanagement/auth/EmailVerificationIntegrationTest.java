package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.auth.LoginRateLimiter;
import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import com.eliascampos.usermanagement.user.UserRole;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.security.email-verification.delivery=none",
        "app.security.single-session=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EmailVerificationIntegrationTest {

    private static final String ADMIN_EMAIL = "admin@email.com";
    private static final String ADMIN_PASSWORD = "admin12345";
    private static final String USER_PASSWORD = "senha12345";

    @TestConfiguration
    static class CaptureConfig {
        @Bean
        @Primary
        CapturingEmailVerificationNotifier capturingEmailVerificationNotifier() {
            return new CapturingEmailVerificationNotifier();
        }
    }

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

    @Autowired
    private CapturingEmailVerificationNotifier notifier;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        loginRateLimiter.clear();
        notifier.clear();
    }

    @Test
    void createUserGeneratesUnverifiedStateAndDeliversToken() throws Exception {
        CreatedUser created = createUser("maria@email.com");

        assertThat(created.token()).isNotBlank();

        User stored = findByEmail("maria@email.com");
        assertThat(stored.isEmailVerified()).isFalse();
        assertThat(stored.getEmailVerificationTokenHash())
                .isNotNull()
                .hasSize(64)
                .isNotEqualTo(created.token())
                .isEqualTo(sha256(created.token()));
        assertThat(stored.getEmailVerificationExpiresAt())
                .isAfter(Instant.now().plus(Duration.ofHours(23)))
                .isBefore(Instant.now().plus(Duration.ofHours(25)));

        // A resposta expõe o estado, nunca o token.
        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminLogin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(userPayload("outra@email.com"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andExpect(jsonPath("$.emailVerificationToken").doesNotExist())
                .andExpect(jsonPath("$.emailVerificationTokenHash").doesNotExist());
    }

    @Test
    void verifyWithValidTokenMarksVerifiedAndClearsToken() throws Exception {
        CreatedUser created = createUser("maria@email.com");

        postVerify(created.token())
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.verified").value(true))
                .andExpect(jsonPath("$.token").doesNotExist());

        User stored = findByEmail("maria@email.com");
        assertThat(stored.isEmailVerified()).isTrue();
        assertThat(stored.getEmailVerificationTokenHash()).isNull();
        assertThat(stored.getEmailVerificationExpiresAt()).isNull();
    }

    @Test
    void verifyAcceptsApiV1AliasAndRejectsReuse() throws Exception {
        CreatedUser created = createUser("maria@email.com");

        mockMvc.perform(post("/api/v1/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", created.token()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        postVerify(created.token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL_VERIFICATION_TOKEN"));
    }

    @Test
    void rejectsInvalidAndExpiredTokens() throws Exception {
        postVerify("token-inexistente")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL_VERIFICATION_TOKEN"));

        CreatedUser created = createUser("maria@email.com");
        User stored = findByEmail("maria@email.com");
        stored.startEmailVerification(stored.getEmailVerificationTokenHash(), Instant.now().minusSeconds(30));
        userRepository.save(stored);

        postVerify(created.token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL_VERIFICATION_TOKEN"));

        assertThat(findByEmail("maria@email.com").isEmailVerified()).isFalse();
    }

    @Test
    void rejectsMissingBlankAndTooLongTokens() throws Exception {
        mockMvc.perform(post("/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        postVerify(" ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        postVerify("x".repeat(101))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void resendRequiresAuthenticationAndIssuesNewTokenInvalidatingPrevious() throws Exception {
        CreatedUser created = createUser("maria@email.com");
        String firstToken = created.token();
        String firstHash = findByEmail("maria@email.com").getEmailVerificationTokenHash();

        mockMvc.perform(post("/auth/resend-verification"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        String accessToken = login("maria@email.com", USER_PASSWORD);
        notifier.clear();

        MvcResult resend = mockMvc.perform(post("/auth/resend-verification")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(content().string(""))
                .andReturn();

        assertThat(resend.getResponse().getContentAsString()).doesNotContain(firstToken);
        List<Sent> sent = notifier.all();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).email()).isEqualTo("maria@email.com");
        assertThat(sent.get(0).token()).isNotEqualTo(firstToken);

        String secondToken = sent.get(0).token();
        assertThat(findByEmail("maria@email.com").getEmailVerificationTokenHash())
                .isNotEqualTo(firstHash)
                .isEqualTo(sha256(secondToken));

        postVerify(firstToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL_VERIFICATION_TOKEN"));
        postVerify(secondToken).andExpect(status().isOk());
    }

    @Test
    void normalLoginStillWorksWhenVerificationNotRequired() throws Exception {
        createUser("maria@email.com");
        postLogin("maria@email.com", USER_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    void exposesVerificationRoutesInOpenApi() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/auth/verify-email")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/auth/resend-verification")));
    }

    @Test
    void clearsPendingVerificationWhenUserIsDeactivated() {
        User user = new User("Maria", "maria@email.com", UserRole.USER, "hash");
        user.startEmailVerification("token-hash", Instant.now().plus(Duration.ofHours(1)));
        user.clearPasswordReset();

        user.changeStatus(false);

        assertThat(user.getEmailVerificationTokenHash()).isNull();
        assertThat(user.getEmailVerificationExpiresAt()).isNull();
    }

    // Helpers

    private CreatedUser createUser(String email) throws Exception {
        String adminAccess = adminLogin();
        notifier.clear();

        MvcResult result = mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(userPayload(email))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("emailVerificationTokenHash");

        List<Sent> sent = notifier.all();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).email()).isEqualTo(email);
        return new CreatedUser(email, sent.get(0).token());
    }

    private Map<String, ?> userPayload(String email) {
        return Map.of(
                "name", "Maria Silva",
                "email", email,
                "password", USER_PASSWORD,
                "role", "USER"
        );
    }

    private String adminLogin() throws Exception {
        if (userRepository.findByEmail(ADMIN_EMAIL).isEmpty()) {
            userRepository.save(new User("Admin", ADMIN_EMAIL, UserRole.ADMIN,
                    passwordEncoder.encode(ADMIN_PASSWORD)));
        }
        return login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    private String login(String email, String password) throws Exception {
        String body = postLogin(email, password)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(body).get("accessToken").asText();
    }

    private ResultActions postLogin(String email, String password) throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("email", email, "password", password))));
    }

    private ResultActions postVerify(String token) throws Exception {
        return mockMvc.perform(post("/auth/verify-email")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("token", token))));
    }

    private User findByEmail(String email) {
        return userRepository.findByEmail(email).orElseThrow();
    }

    private String json(Map<String, ?> value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record CreatedUser(String email, String token) {
    }

    static final class CapturingEmailVerificationNotifier implements EmailVerificationNotifier {
        private final List<Sent> sent = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void send(String email, String token, Instant expiresAt) {
            sent.add(new Sent(email, token, expiresAt));
        }

        List<Sent> all() {
            synchronized (sent) {
                return List.copyOf(sent);
            }
        }

        void clear() {
            sent.clear();
        }
    }

    record Sent(String email, String token, Instant expiresAt) {
    }
}
