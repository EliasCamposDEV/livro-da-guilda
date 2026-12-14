package com.eliascampos.usermanagement.session;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.UUID;

/**
 * Sessao de login de um usuario. O refresh token carrega o id desta sessao,
 * entao revogar aqui derruba o refresh correspondente.
 *
 * O access token continua valido ate expirar (1 h); a revogacao vale de imediato
 * para o refresh e para a lista de sessoes.
 */
@Document(collection = "sessoes")
public class UserSession {

    @Id
    private String id;

    @Indexed
    private String userId;

    private String userAgent;

    private String ip;

    private Instant createdAt;

    private Instant lastSeenAt;

    private Instant revokedAt;

    /** tokenVersion do usuario no momento em que a sessao foi tocada pela ultima vez. */
    private int tokenVersionAtIssue;

    protected UserSession() {
        // Construtor exigido pelo Spring Data MongoDB.
    }

    public UserSession(String userId, String userAgent, String ip, int tokenVersionAtIssue) {
        this.id = UUID.randomUUID().toString();
        this.userId = userId;
        this.userAgent = truncate(userAgent, 200);
        this.ip = truncate(ip, 60);
        this.createdAt = Instant.now();
        this.lastSeenAt = this.createdAt;
        this.tokenVersionAtIssue = tokenVersionAtIssue;
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return "desconhecido";
        }
        String trimmed = value.strip();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    public void touch(int tokenVersion) {
        this.lastSeenAt = Instant.now();
        this.tokenVersionAtIssue = tokenVersion;
    }

    public void revoke() {
        if (this.revokedAt == null) {
            this.revokedAt = Instant.now();
        }
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public String getIp() {
        return ip;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public int getTokenVersionAtIssue() {
        return tokenVersionAtIssue;
    }
}
