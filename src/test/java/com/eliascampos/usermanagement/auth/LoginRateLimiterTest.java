package com.eliascampos.usermanagement.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoginRateLimiterTest {

    @Test
    void lockIsStableAcrossFailuresAndReset() {
        LoginRateLimiter rateLimiter = new LoginRateLimiter(new LocalRateLimitStore());
        String account = "maria@email.com";
        Object before = rateLimiter.lock(account);

        rateLimiter.recordFailure(account + "@127.0.0.1");
        rateLimiter.reset(account + "@127.0.0.1");

        assertThat(rateLimiter.lock(account)).isSameAs(before);
    }

    @Test
    void accountLocksAfterFiveFailuresFromAnyIpAndClearsOnReset() {
        LoginRateLimiter rateLimiter = new LoginRateLimiter(new LocalRateLimitStore());
        String email = "conta@email.com";
        for (int i = 0; i < 5; i++) {
            rateLimiter.recordFailureAccount(email);
        }
        assertThatThrownBy(() -> rateLimiter.checkAccount(email))
                .isInstanceOf(TooManyAttemptsException.class)
                .extracting(e -> ((TooManyAttemptsException) e).getRetryAfterSeconds())
                .isEqualTo(900L);

        rateLimiter.resetAccount(email);
        assertThatCode(() -> rateLimiter.checkAccount(email)).doesNotThrowAnyException();
    }

    @Test
    void accountLockIsIsolatedPerAccount() {
        LoginRateLimiter rateLimiter = new LoginRateLimiter(new LocalRateLimitStore());
        String locked = "bloqueada@email.com";
        String other = "outra@email.com";
        for (int i = 0; i < 5; i++) {
            rateLimiter.recordFailureAccount(locked);
        }
        assertThatThrownBy(() -> rateLimiter.checkAccount(locked)).isInstanceOf(TooManyAttemptsException.class);
        assertThatCode(() -> rateLimiter.checkAccount(other)).doesNotThrowAnyException();
    }
}
