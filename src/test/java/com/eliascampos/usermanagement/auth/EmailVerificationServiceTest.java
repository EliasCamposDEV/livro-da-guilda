package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import com.eliascampos.usermanagement.user.UserRole;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailVerificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-11T12:00:00Z");

    @Test
    void issueForUsesSecureTokenSha256HashTtlAndOverwritesPreviousToken() {
        UserRepository repository = mock(UserRepository.class);
        RecordingNotifier notifier = new RecordingNotifier();
        EmailVerificationService service = service(repository, Optional.of(notifier));
        User user = user();
        user.startEmailVerification("token-antigo", NOW.minus(Duration.ofHours(1)));

        service.issueFor(user);

        assertThat(notifier.token).isNotBlank();
        assertThat(notifier.token).hasSize(43); // 32 bytes em Base64 URL-safe sem padding
        assertThat(notifier.token).matches("[A-Za-z0-9_-]+");
        assertThat(notifier.expiresAt).isEqualTo(NOW.plus(Duration.ofHours(24)));
        assertThat(user.getEmailVerificationTokenHash())
                .isNotEqualTo(notifier.token)
                .isNotEqualTo("token-antigo")
                .hasSize(64);
        assertThat(user.getEmailVerificationExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
        verify(repository).save(user);
    }

    @Test
    void notifierFailureIsLoggedAndSwallowed() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationNotifier failing = (email, token, expiresAt) -> {
            throw new RuntimeException("canal fora do ar");
        };
        EmailVerificationService service = service(repository, Optional.of(failing));
        User user = user();

        assertThatCode(() -> service.issueFor(user)).doesNotThrowAnyException();
        assertThat(user.getEmailVerificationTokenHash()).isNotBlank();
        verify(repository).save(user);
    }

    @Test
    void absentNotifierDoesNotPreventTokenCreation() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationService service = service(repository, Optional.empty());
        User user = user();

        assertThatCode(() -> service.issueFor(user)).doesNotThrowAnyException();
        assertThat(user.getEmailVerificationTokenHash()).isNotBlank();
    }

    @Test
    void verifyRejectsBlankUnknownExpiredAndNullTokens() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationService service = service(repository, Optional.empty());

        assertThatThrownBy(() -> service.verify(null)).isInstanceOf(InvalidEmailVerificationTokenException.class);
        assertThatThrownBy(() -> service.verify(" ")).isInstanceOf(InvalidEmailVerificationTokenException.class);
        assertThatThrownBy(() -> service.verify("x")).isInstanceOf(InvalidEmailVerificationTokenException.class);
    }

    @Test
    void verifyExpiredTokenClearsPendingVerification() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationService service = service(repository, Optional.empty());
        User user = user();
        user.startEmailVerification("hash", NOW.minusSeconds(1));
        when(repository.findByEmailVerificationTokenHash(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.verify("token")).isInstanceOf(InvalidEmailVerificationTokenException.class);
        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.getEmailVerificationTokenHash()).isNull();
        assertThat(user.getEmailVerificationExpiresAt()).isNull();
    }

    @Test
    void verifyValidTokenMarksVerifiedAndClearsPendingVerification() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationService service = service(repository, Optional.empty());
        User user = user();
        user.startEmailVerification("hash", NOW.plusSeconds(60));
        // O hash no banco deve ser o SHA-256 do token bruto.
        String token = "token";
        String tokenHash = sha256(token);
        user.clearEmailVerification();
        user.startEmailVerification(tokenHash, NOW.plusSeconds(60));
        when(repository.findByEmailVerificationTokenHash(tokenHash)).thenReturn(Optional.of(user));

        service.verify(token);

        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getEmailVerificationTokenHash()).isNull();
        assertThat(user.getEmailVerificationExpiresAt()).isNull();
    }

    @Test
    void resendRequiresKnownUserAndIssuesFreshToken() {
        UserRepository repository = mock(UserRepository.class);
        EmailVerificationService service = service(repository, Optional.empty());
        User user = user();
        user.startEmailVerification("old", NOW.plusSeconds(60));
        when(repository.findById("id-1")).thenReturn(Optional.of(user));
        when(repository.findById("missing")).thenReturn(Optional.empty());

        service.resend("id-1");

        assertThat(user.getEmailVerificationTokenHash()).isNotEqualTo("old");
        assertThatThrownBy(() -> service.resend("missing"))
                .isInstanceOf(com.eliascampos.usermanagement.exception.ResourceNotFoundException.class);
    }

    @Test
    void clearEmailVerificationOnlyClearsPendingState() {
        User user = user();
        user.startEmailVerification("hash", NOW.plusSeconds(60));
        user.verifyEmail();
        user.startEmailVerification("hash-2", NOW.plusSeconds(60));

        user.clearEmailVerification();

        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getEmailVerificationTokenHash()).isNull();
        assertThat(user.getEmailVerificationExpiresAt()).isNull();
    }

    private EmailVerificationService service(UserRepository repository, Optional<EmailVerificationNotifier> notifier) {
        return new EmailVerificationService(repository, notifier,
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(24));
    }

    private User user() {
        return new User("Maria Silva", "maria@email.com", UserRole.USER, "password-hash");
    }

    private static String sha256(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class RecordingNotifier implements EmailVerificationNotifier {
        private String token;
        private Instant expiresAt;

        @Override
        public void send(String email, String token, Instant expiresAt) {
            this.token = token;
            this.expiresAt = expiresAt;
        }
    }
}
