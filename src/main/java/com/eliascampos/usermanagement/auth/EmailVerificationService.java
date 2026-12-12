package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.exception.ResourceNotFoundException;
import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder TOKEN_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final int TOKEN_BYTES = 32;
    private static final String HASH_ALGORITHM = "SHA-256";

    private final UserRepository userRepository;
    private final Optional<EmailVerificationNotifier> notifier;
    private final Clock clock;
    private final Duration tokenTtl;

    public EmailVerificationService(UserRepository userRepository,
                                    Optional<EmailVerificationNotifier> notifier,
                                    Clock clock,
                                    @Value("${app.security.email-verification.token-ttl:PT24H}") Duration tokenTtl) {
        this.userRepository = userRepository;
        this.notifier = notifier;
        this.clock = clock;
        this.tokenTtl = tokenTtl;
    }

    /**
     * Gera um novo token, invalida qualquer token anterior, salva o hash e
     * entrega o token bruto pelo canal configurado. Falha de entrega nao
     * impede o chamador de concluir a operacao.
     */
    public void issueFor(User user) {
        String token = generateToken();
        String tokenHash = hashToken(token);
        Instant expiresAt = clock.instant().plus(tokenTtl);
        user.startEmailVerification(tokenHash, expiresAt);
        userRepository.save(user);

        EmailVerificationNotifier sender = notifier.orElse(null);
        if (sender == null) {
            return;
        }
        try {
            sender.send(user.getEmail(), token, expiresAt);
        } catch (RuntimeException ex) {
            log.error("Falha ao entregar token de verificacao de e-mail para {}", user.getEmail(), ex);
        }
    }

    public void verify(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidEmailVerificationTokenException();
        }

        String tokenHash = hashToken(token);
        User user = userRepository.findByEmailVerificationTokenHash(tokenHash)
                .orElseThrow(InvalidEmailVerificationTokenException::new);

        Instant now = clock.instant();
        if (user.getEmailVerificationExpiresAt() == null
                || !user.getEmailVerificationExpiresAt().isAfter(now)) {
            user.clearEmailVerification();
            userRepository.save(user);
            throw new InvalidEmailVerificationTokenException();
        }

        user.verifyEmail();
        userRepository.save(user);
    }

    public void resend(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario nao encontrado para o id " + userId));
        issueFor(user);
    }

    private String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return TOKEN_ENCODER.encodeToString(bytes);
    }

    private String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance(HASH_ALGORITHM);
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponivel", ex);
        }
    }
}
