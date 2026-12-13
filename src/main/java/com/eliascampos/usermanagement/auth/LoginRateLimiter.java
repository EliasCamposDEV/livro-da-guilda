package com.eliascampos.usermanagement.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Janela fixa de tentativas de login por chave (e-mail + IP) e por IP.
 * Os contadores ficam no RateLimitStore: locais por padrao, compartilhados no Redis.
 * Locks usam stripes fixas: limitam a memoria e serializam logins da mesma conta.
 */
@Component
public class LoginRateLimiter {

    static final int MAX_ATTEMPTS = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int MAX_PER_IP = 30;
    private static final int LOCK_STRIPES = 256;

    // Bloqueio por conta, independente de IP: pune quem troca de IP para continuar tentando.
    private static final int ACCOUNT_SHORT_MAX = 5;
    private static final Duration ACCOUNT_SHORT_WINDOW = Duration.ofMinutes(15);
    private static final int ACCOUNT_MEDIUM_MAX = 10;
    private static final Duration ACCOUNT_MEDIUM_WINDOW = Duration.ofHours(1);
    private static final int ACCOUNT_LONG_MAX = 20;
    private static final Duration ACCOUNT_LONG_WINDOW = Duration.ofHours(24);

    private final RateLimitStore store;
    private final Object[] locks = new Object[LOCK_STRIPES];

    @Autowired
    public LoginRateLimiter(RateLimitStore store) {
        this.store = store;
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
    }

    public void check(String key) {
        if (store.get("login:" + key, WINDOW).count() >= MAX_ATTEMPTS) {
            throw new TooManyAttemptsException(WINDOW);
        }
    }

    public void recordFailure(String key) {
        store.increment("login:" + key, WINDOW);
    }

    public void reset(String key) {
        store.reset("login:" + key);
    }

    public void checkIp(String ip) {
        if (store.get("login-ip:" + ip, WINDOW).count() >= MAX_PER_IP) {
            throw new TooManyAttemptsException(WINDOW);
        }
    }

    public void recordFailureIp(String ip) {
        store.increment("login-ip:" + ip, WINDOW);
    }

    /**
     * Bloqueio progressivo por conta, somando falhas de qualquer IP:
     * 5 em 15 min, 10 em 1 h e 20 em 24 h.
     */
    public void checkAccount(String email) {
        if (store.get("login-acct:" + email, ACCOUNT_SHORT_WINDOW).count() >= ACCOUNT_SHORT_MAX) {
            throw new TooManyAttemptsException(ACCOUNT_SHORT_WINDOW);
        }
        if (store.get("login-acct-med:" + email, ACCOUNT_MEDIUM_WINDOW).count() >= ACCOUNT_MEDIUM_MAX) {
            throw new TooManyAttemptsException(ACCOUNT_MEDIUM_WINDOW);
        }
        if (store.get("login-acct-day:" + email, ACCOUNT_LONG_WINDOW).count() >= ACCOUNT_LONG_MAX) {
            throw new TooManyAttemptsException(ACCOUNT_LONG_WINDOW);
        }
    }

    public void recordFailureAccount(String email) {
        store.increment("login-acct:" + email, ACCOUNT_SHORT_WINDOW);
        store.increment("login-acct-med:" + email, ACCOUNT_MEDIUM_WINDOW);
        store.increment("login-acct-day:" + email, ACCOUNT_LONG_WINDOW);
    }

    public void resetAccount(String email) {
        store.reset("login-acct:" + email);
        store.reset("login-acct-med:" + email);
        store.reset("login-acct-day:" + email);
    }

    /** Limite de tentativas de codigo 2FA por conta, independente de IP. */
    public void checkTwoFactor(String userId) {
        if (store.get("login-2fa:" + userId, WINDOW).count() >= MAX_ATTEMPTS) {
            throw new TooManyAttemptsException(WINDOW);
        }
    }

    public void recordFailureTwoFactor(String userId) {
        store.increment("login-2fa:" + userId, WINDOW);
    }

    public void resetTwoFactor(String userId) {
        store.reset("login-2fa:" + userId);
    }

    /** Retorna um lock por conta para serializar check/record/reset e evitar corrida. */
    public Object lock(String key) {
        return locks[Math.floorMod(key.hashCode(), locks.length)];
    }

    /** Zera o estado; usado pelos testes para isolar cenarios. */
    public void clear() {
        store.clear();
    }
}
