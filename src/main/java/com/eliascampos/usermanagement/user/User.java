package com.eliascampos.usermanagement.user;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

import java.io.Serializable;
import java.time.Instant;

@Document(collection = "usuarios")
public class User implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    private String id;

    private String name;

    private String nameNormalized;

    private String email;

    private String passwordHash;

    // Hashes das senhas anteriores, do mais antigo ao mais recente. Limitado pela politica.
    private java.util.List<String> previousPasswordHashes = new java.util.ArrayList<>();

    private String passwordResetTokenHash;

    private Instant passwordResetExpiresAt;

    private boolean emailVerified;

    private String emailVerificationTokenHash;

    private Instant emailVerificationExpiresAt;

    // Segredo TOTP (base32). So vale quando twoFactorEnabled e true.
    private String totpSecret;

    private boolean twoFactorEnabled;

    private UserRole role;

    private boolean active;

    // Versao do refresh token em vigor: cada refresh emitido carrega este numero e a rotacao o incrementa.
    private int tokenVersion;

    private Instant createdAt;

    private Instant updatedAt;

    @Version
    private Long version;

    protected User() {
        // Construtor exigido pelo Spring Data MongoDB.
    }

    public User(String name, String email, UserRole role, String passwordHash) {
        this.name = name.trim();
        this.nameNormalized = normalizeName(name);
        this.email = email;
        this.role = role;
        this.passwordHash = passwordHash;
        this.active = true;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public void update(String name, String email, UserRole role) {
        this.name = name.trim();
        this.nameNormalized = normalizeName(name);
        this.email = email;
        this.role = role;
        this.updatedAt = Instant.now();
    }

    public void changeStatus(boolean active) {
        this.active = active;
        this.updatedAt = Instant.now();
        if (!active) {
            // Usuario inativo nao pode manter um token de redefinicao pendente.
            clearPasswordReset();
            // Usuario inativo nao pode manter uma verificacao de e-mail pendente.
            clearEmailVerification();
        }
    }

    public void anonymize(String anonymizedName, String anonymizedEmail, String invalidPasswordHash) {
        this.name = anonymizedName.trim();
        this.nameNormalized = normalizeName(anonymizedName);
        this.email = anonymizedEmail;
        this.passwordHash = invalidPasswordHash;
        this.previousPasswordHashes = new java.util.ArrayList<>();
        this.active = false;
        clearPasswordReset();
        clearEmailVerification();
        this.totpSecret = null;
        this.twoFactorEnabled = false;
        this.tokenVersion++;
        this.updatedAt = Instant.now();
    }

    public void changePassword(String passwordHash) {
        changePassword(passwordHash, 0);
    }

    public void changePassword(String newPasswordHash, int historyLength) {
        if (historyLength > 0 && this.passwordHash != null) {
            if (this.previousPasswordHashes == null) {
                this.previousPasswordHashes = new java.util.ArrayList<>();
            }
            this.previousPasswordHashes.add(this.passwordHash);
            while (this.previousPasswordHashes.size() > historyLength) {
                this.previousPasswordHashes.remove(0);
            }
        }
        this.passwordHash = newPasswordHash;
        this.updatedAt = Instant.now();
        clearPasswordReset();
    }

    public void startPasswordReset(String tokenHash, Instant expiresAt) {
        this.passwordResetTokenHash = tokenHash;
        this.passwordResetExpiresAt = expiresAt;
    }

    public void clearPasswordReset() {
        this.passwordResetTokenHash = null;
        this.passwordResetExpiresAt = null;
    }

    public void startEmailVerification(String tokenHash, Instant expiresAt) {
        this.emailVerificationTokenHash = tokenHash;
        this.emailVerificationExpiresAt = expiresAt;
    }

    /**
     * Troca o e-mail e derruba a verificacao anterior: o endereco novo so vale
     * depois de confirmado. Invalida tokens antigos porque o e-mail e a identidade de login.
     */
    public void changeEmail(String newEmail) {
        this.email = newEmail;
        this.emailVerified = false;
        clearEmailVerification();
        this.tokenVersion++;
        this.updatedAt = Instant.now();
    }

    public void verifyEmail() {
        this.emailVerified = true;
        clearEmailVerification();
        this.updatedAt = Instant.now();
    }

    public void clearEmailVerification() {
        this.emailVerificationTokenHash = null;
        this.emailVerificationExpiresAt = null;
    }

    public void rotateTokenVersion() {
        this.tokenVersion++;
    }

    /** Guarda um segredo TOTP pendente; a conta so passa a exigir 2FA no enable. */
    public void startTwoFactorSetup(String secret) {
        this.totpSecret = secret;
        this.twoFactorEnabled = false;
        this.updatedAt = Instant.now();
    }

    public void enableTwoFactor() {
        this.twoFactorEnabled = true;
        this.updatedAt = Instant.now();
    }

    public void disableTwoFactor() {
        this.twoFactorEnabled = false;
        this.totpSecret = null;
        this.updatedAt = Instant.now();
    }

    public String getTotpSecret() {
        return totpSecret;
    }

    public boolean isTwoFactorEnabled() {
        return twoFactorEnabled;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getNameNormalized() {
        return nameNormalized;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public java.util.List<String> getPreviousPasswordHashes() {
        return previousPasswordHashes == null
                ? java.util.List.of()
                : java.util.List.copyOf(previousPasswordHashes);
    }

    public String getPasswordResetTokenHash() {
        return passwordResetTokenHash;
    }

    public Instant getPasswordResetExpiresAt() {
        return passwordResetExpiresAt;
    }

    public boolean isEmailVerified() {
        return emailVerified;
    }

    public String getEmailVerificationTokenHash() {
        return emailVerificationTokenHash;
    }

    public Instant getEmailVerificationExpiresAt() {
        return emailVerificationExpiresAt;
    }

    public UserRole getRole() {
        return role;
    }

    public boolean isActive() {
        return active;
    }

    public int getTokenVersion() {
        return tokenVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    private static String normalizeName(String name) {
        return name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
