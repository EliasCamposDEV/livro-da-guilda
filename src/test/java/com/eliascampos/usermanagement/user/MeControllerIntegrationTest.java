package com.eliascampos.usermanagement.user;

import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditEvent;
import com.eliascampos.usermanagement.audit.AuditEventRepository;
import com.eliascampos.usermanagement.auth.LoginRateLimiter;
import com.eliascampos.usermanagement.exception.ResourceNotFoundException;
import com.eliascampos.usermanagement.user.dto.MeExportResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MeControllerIntegrationTest {

    private static final String EXPORT = "/api/v1/me/export";
    private static final String ME = "/api/v1/me";
    private static final String ORIGINAL_EMAIL = "maria@email.com";
    private static final String OTHER_EMAIL = "outro@email.com";
    private static final String ORIGINAL_PASSWORD = "senha12345";
    private static final String ORIGINAL_NAME = "Maria Silva";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private LoginRateLimiter loginRateLimiter;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        auditEventRepository.deleteAll();
        loginRateLimiter.clear();
    }

    @Test
    void exportReturnsOnlyOwnAccountDataWithoutSecretsForAnyAuthenticatedRole() throws Exception {
        User saved = userRepository.save(new User(ORIGINAL_NAME, ORIGINAL_EMAIL, UserRole.USER,
                passwordEncoder.encode(ORIGINAL_PASSWORD)));
        String userId = saved.getId();
        String originalPasswordHash = saved.getPasswordHash();

        User other = userRepository.save(new User("Outro Usuario", OTHER_EMAIL, UserRole.ADMIN,
                passwordEncoder.encode("senha-outra")));

        String token = login(ORIGINAL_EMAIL, ORIGINAL_PASSWORD);

        MvcResult result = mockMvc.perform(get(EXPORT)
                        .param("id", other.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.exportedAt").isNotEmpty())
                .andExpect(jsonPath("$.profile.id").value(userId))
                .andExpect(jsonPath("$.profile.name").value(ORIGINAL_NAME))
                .andExpect(jsonPath("$.profile.email").value(ORIGINAL_EMAIL))
                .andExpect(jsonPath("$.profile.role").value("USER"))
                .andExpect(jsonPath("$.profile.emailVerified").value(false))
                .andExpect(jsonPath("$.profile.active").value(true))
                .andExpect(jsonPath("$.profile.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.profile.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.profile.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.profile.passwordResetTokenHash").doesNotExist())
                .andExpect(jsonPath("$.profile.passwordResetExpiresAt").doesNotExist())
                .andExpect(jsonPath("$.profile.emailVerificationTokenHash").doesNotExist())
                .andExpect(jsonPath("$.profile.emailVerificationExpiresAt").doesNotExist())
                .andExpect(jsonPath("$.profile.tokenVersion").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.tokenVersion").doesNotExist())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain(
                "passwordHash",
                "passwordResetTokenHash",
                "passwordResetExpiresAt",
                "emailVerificationTokenHash",
                "emailVerificationExpiresAt",
                "tokenVersion",
                "passwordReset",
                "emailVerification",
                originalPasswordHash,
                ORIGINAL_PASSWORD,
                OTHER_EMAIL,
                other.getName());

        // Garante que o DTO serializado continua sendo o contrato publicado.
        MeExportResponse exported = objectMapper.readValue(body, MeExportResponse.class);
        assertThat(exported.profile().id()).isEqualTo(userId);
        assertThat(exported.profile().email()).isEqualTo(ORIGINAL_EMAIL);
    }

    @Test
    void exportRequiresAuthentication() throws Exception {
        mockMvc.perform(get(EXPORT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void exportReturns404WhenTokenSubjectNoLongerExists() {
        assertThatThrownBy(() -> userService.exportAccount("id-inexistente"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deleteAnonymizesOnlyTheTokenUserAndInvalidatesCredentialsAndTokens() throws Exception {
        User saved = userRepository.save(new User(ORIGINAL_NAME, ORIGINAL_EMAIL, UserRole.USER,
                passwordEncoder.encode(ORIGINAL_PASSWORD)));
        saved.startPasswordReset("reset-token-hash", Instant.now().plusSeconds(3600));
        saved.startEmailVerification("email-verification-token-hash", Instant.now().plusSeconds(3600));
        saved = userRepository.save(saved);

        String userId = saved.getId();
        String originalEmail = saved.getEmail();
        UserRole originalRole = saved.getRole();

        User otherSaved = userRepository.save(new User("Administrador Outro", OTHER_EMAIL, UserRole.ADMIN,
                passwordEncoder.encode("senha-outra")));
        String otherId = otherSaved.getId();
        String otherPasswordHash = otherSaved.getPasswordHash();

        String token = login(originalEmail, ORIGINAL_PASSWORD);

        User before = userRepository.findById(userId).orElseThrow();
        String originalPasswordHash = before.getPasswordHash();
        int tokenVersionBefore = before.getTokenVersion();

        mockMvc.perform(delete(ME).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());

        User after = userRepository.findById(userId).orElseThrow();
        String anonymizedEmail = "deleted+" + userId + "@anon.invalid";

        assertThat(after.getId()).isEqualTo(userId);
        assertThat(after.getName()).isEqualTo("Usuario removido");
        assertThat(after.getNameNormalized()).isEqualTo("usuario removido");
        assertThat(after.getEmail()).isEqualTo(anonymizedEmail);
        assertThat(after.getEmail()).isNotEqualTo(originalEmail);
        assertThat(after.isActive()).isFalse();
        assertThat(after.getRole()).isEqualTo(originalRole);
        assertThat(after.getCreatedAt()).isEqualTo(before.getCreatedAt());
        assertThat(after.getUpdatedAt()).isNotNull();
        assertThat(after.getUpdatedAt()).isAfterOrEqualTo(before.getUpdatedAt());
        assertThat(after.getTokenVersion()).isEqualTo(tokenVersionBefore + 1);
        assertThat(after.getPasswordResetTokenHash()).isNull();
        assertThat(after.getPasswordResetExpiresAt()).isNull();
        assertThat(after.getEmailVerificationTokenHash()).isNull();
        assertThat(after.getEmailVerificationExpiresAt()).isNull();
        assertThat(after.getPasswordHash()).isNotBlank();
        assertThat(after.getPasswordHash()).isNotEqualTo(originalPasswordHash);
        assertThat(passwordEncoder.matches(ORIGINAL_PASSWORD, after.getPasswordHash())).isFalse();
        assertThat(passwordEncoder.matches("qualquer-outra-senha", after.getPasswordHash())).isFalse();

        User otherAfter = userRepository.findById(otherId).orElseThrow();
        assertThat(otherAfter.getName()).isEqualTo(otherSaved.getName());
        assertThat(otherAfter.getEmail()).isEqualTo(OTHER_EMAIL);
        assertThat(otherAfter.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(otherAfter.isActive()).isTrue();
        assertThat(otherAfter.getPasswordHash()).isEqualTo(otherPasswordHash);
        assertThat(otherAfter.getTokenVersion()).isEqualTo(otherSaved.getTokenVersion());
        assertThat(otherAfter.getPasswordResetTokenHash()).isEqualTo(otherSaved.getPasswordResetTokenHash());
        assertThat(otherAfter.getEmailVerificationTokenHash()).isEqualTo(otherSaved.getEmailVerificationTokenHash());

        List<AuditEvent> accountDeletedEvents = auditEventRepository.findByAction(AuditAction.USER_DELETED)
                .stream()
                .filter(event -> userId.equals(event.getTargetUserId()))
                .toList();
        assertThat(accountDeletedEvents).hasSize(1);
        AuditEvent event = accountDeletedEvents.getFirst();
        assertThat(event.getTargetUserEmail()).isNotEqualTo(originalEmail);
        assertThat(event.getActorEmail()).isNotEqualTo(originalEmail);
        assertThat(event.getDetails()).containsEntry("userId", userId).containsEntry("source", "SELF_SERVICE");
        String auditText = event.getActorEmail() + event.getTargetUserEmail() + event.getDetails();
        assertThat(auditText).doesNotContain(originalEmail);

        mockMvc.perform(get(EXPORT).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized());

        postLogin(originalEmail, ORIGINAL_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void myAuditListsOnlyOwnEventsAndFiltersByAction() throws Exception {
        User me = userRepository.save(new User(ORIGINAL_NAME, ORIGINAL_EMAIL, UserRole.USER,
                passwordEncoder.encode(ORIGINAL_PASSWORD)));
        User other = userRepository.save(new User("Outro Usuario", OTHER_EMAIL, UserRole.ADMIN,
                passwordEncoder.encode("senha-outra")));
        auditEventRepository.save(new AuditEvent(ORIGINAL_EMAIL, "USER", AuditAction.PASSWORD_CHANGED,
                me.getId(), ORIGINAL_EMAIL, Map.of("field", "password"), "127.0.0.1"));
        auditEventRepository.save(new AuditEvent(ORIGINAL_EMAIL, "USER", AuditAction.USER_LOGGED_OUT,
                me.getId(), ORIGINAL_EMAIL, Map.of("field", "logout"), "127.0.0.1"));
        auditEventRepository.save(new AuditEvent(OTHER_EMAIL, "ADMIN", AuditAction.USER_UPDATED,
                other.getId(), OTHER_EMAIL, Map.of("field", "name"), "127.0.0.1"));

        String token = login(ORIGINAL_EMAIL, ORIGINAL_PASSWORD);

        MvcResult all = mockMvc.perform(get(ME + "/audit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        var content = objectMapper.readTree(all.getResponse().getContentAsString()).get("content");
        assertThat(content.size()).isEqualTo(2);
        for (var event : content) {
            assertThat(event.get("targetUserEmail").asText()).isEqualTo(ORIGINAL_EMAIL);
        }

        MvcResult filtered = mockMvc.perform(get(ME + "/audit")
                        .param("action", "PASSWORD_CHANGED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        var filteredContent = objectMapper.readTree(filtered.getResponse().getContentAsString()).get("content");
        assertThat(filteredContent.size()).isEqualTo(1);
        assertThat(filteredContent.get(0).get("action").asText()).isEqualTo("PASSWORD_CHANGED");
    }

    @Test
    void myAuditRequiresAuthentication() throws Exception {
        mockMvc.perform(get(ME + "/audit"))
                .andExpect(status().isUnauthorized());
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

    private String json(Map<String, ?> value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
