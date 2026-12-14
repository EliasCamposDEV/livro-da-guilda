package com.eliascampos.usermanagement.security;

import com.eliascampos.usermanagement.auth.InvalidRefreshTokenException;
import com.eliascampos.usermanagement.auth.InvalidTwoFactorException;
import com.eliascampos.usermanagement.auth.dto.TokenResponse;
import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditService;
import com.eliascampos.usermanagement.session.SessionService;
import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import com.mongodb.client.result.UpdateResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class JwtService {

    public static final String TOKEN_TYPE_CLAIM = "type";
    public static final String ACCESS_TOKEN_TYPE = "access";
    public static final String REFRESH_TOKEN_TYPE = "refresh";
    public static final String TWO_FACTOR_TOKEN_TYPE = "2fa";
    /** Id da sessao (UserSession) a que o token pertence. */
    public static final String SESSION_CLAIM = "sid";

    private static final String ROLES_CLAIM = "roles";
    private static final String TOKEN_VERSION_CLAIM = "ver";

    private final JwtEncoder jwtEncoder;
    private final JwtDecoder refreshTokenDecoder;
    private final JwtDecoder twoFactorTokenDecoder;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final AuditService auditService;
    private final SessionService sessionService;
    private final String issuer;
    private final long accessTtlSeconds;
    private final long refreshTtlSeconds;
    private final long twoFactorTtlSeconds;

    public JwtService(JwtEncoder jwtEncoder,
                      @Qualifier("refreshTokenDecoder") JwtDecoder refreshTokenDecoder,
                      @Qualifier("twoFactorTokenDecoder") JwtDecoder twoFactorTokenDecoder,
                      UserRepository userRepository,
                       MongoTemplate mongoTemplate,
                      AuditService auditService,
                      SessionService sessionService,
                      @Value("${app.security.jwt.secret}") String secret,
@Value("${app.security.jwt.issuer}") String issuer,
                      @Value("${app.security.jwt.ttl-seconds}") long accessTtlSeconds,
                      @Value("${app.security.jwt.refresh-ttl-seconds}") long refreshTtlSeconds,
                      @Value("${app.security.two-factor.challenge-ttl-seconds:300}") long twoFactorTtlSeconds) {
        this.jwtEncoder = jwtEncoder;
        this.refreshTokenDecoder = refreshTokenDecoder;
        this.twoFactorTokenDecoder = twoFactorTokenDecoder;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.auditService = auditService;
        this.sessionService = sessionService;
        this.issuer = issuer;
        this.accessTtlSeconds = accessTtlSeconds;
        this.refreshTtlSeconds = refreshTtlSeconds;
        this.twoFactorTtlSeconds = twoFactorTtlSeconds;
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("JWT_SECRET deve ter pelo menos 32 caracteres");
        }
    }

    public TokenResponse issue(User user, String sessionId) {
        Instant now = Instant.now();
        return new TokenResponse(
                encode(user, ACCESS_TOKEN_TYPE, now, accessTtlSeconds, sessionId),
                "Bearer",
                accessTtlSeconds,
                encode(user, REFRESH_TOKEN_TYPE, now, refreshTtlSeconds, sessionId),
                refreshTtlSeconds);
    }

    /** Emite um desafio curto para o segundo fator; nao da acesso sozinho. */
    public String issueTwoFactorChallenge(User user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.getId())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(twoFactorTtlSeconds))
                .claim(TOKEN_TYPE_CLAIM, TWO_FACTOR_TOKEN_TYPE)
                .claim(TOKEN_VERSION_CLAIM, String.valueOf(user.getTokenVersion()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public long twoFactorTtlSeconds() {
        return twoFactorTtlSeconds;
    }

    /**
     * Valida o desafio de 2FA e devolve o usuario correspondente. Rejeita token de outro
     * tipo, expirado, ou emitido antes de uma troca de senha (tokenVersion diferente).
     */
    public User resolveTwoFactorChallenge(String challengeToken) {
        Jwt jwt;
        try {
            jwt = twoFactorTokenDecoder.decode(challengeToken);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new InvalidTwoFactorException();
        }
        String versionClaim = jwt.getClaimAsString(TOKEN_VERSION_CLAIM);
        if (versionClaim == null) {
            throw new InvalidTwoFactorException();
        }
        int expected;
        try {
            expected = Integer.parseInt(versionClaim);
        } catch (NumberFormatException ex) {
            throw new InvalidTwoFactorException();
        }
        User user = userRepository.findById(jwt.getSubject())
                .filter(User::isActive)
                .filter(u -> u.isTwoFactorEnabled())
                .filter(u -> u.getTokenVersion() == expected)
                .orElseThrow(InvalidTwoFactorException::new);
        return user;
    }

    public TokenResponse refresh(String refreshToken) {
        return refresh(refreshToken, true);
    }

    public TokenResponse refresh(String refreshToken, boolean rotateVersion) {
        Jwt jwt;
        try {
            jwt = refreshTokenDecoder.decode(refreshToken);
        } catch (JwtException ex) {
            throw new InvalidRefreshTokenException();
        }

        String userId = jwt.getSubject();
        String sessionId = jwt.getClaimAsString(SESSION_CLAIM);
        if (!sessionService.isUsable(userId, sessionId)) {
            // sessao revogada (logout em outro dispositivo, exclusao, etc.)
            throw new InvalidRefreshTokenException();
        }
        String expectedVersion = jwt.getClaimAsString(TOKEN_VERSION_CLAIM);
        int expected;
        try {
            expected = Integer.parseInt(expectedVersion);
        } catch (NumberFormatException ex) {
            throw new InvalidRefreshTokenException();
        }

        if (!rotateVersion) {
            // Demo compartilhada: nao incrementa tokenVersion para nao deslogar outros visitantes.
            User current = userRepository.findById(userId)
                    .filter(User::isActive)
                    .filter(user -> user.getTokenVersion() == expected)
                    .orElseThrow(InvalidRefreshTokenException::new);
            return issue(current, sessionId);
        }

        // Rotacao atomica: incrementa tokenVersion apenas se o valor atual for igual
        // ao do token (e o usuario existir e estar ativo). Evita reuso concorrente.
        Query query = Query.query(Criteria.where("_id").is(userId)
                .and("active").is(true)
                .and("tokenVersion").is(expected));
        Update update = new Update().inc("tokenVersion", 1).inc("version", 1);
        UpdateResult result = mongoTemplate.updateFirst(query, update, User.class);
        if (result.getModifiedCount() == 0) {
            try {
                User existing = userRepository.findById(userId).orElse(null);
                if (existing != null && existing.isActive()
                        && existing.getTokenVersion() != expected) {
                    auditService.recordForActor(AuditAction.REFRESH_TOKEN_REUSED, "system",
                            existing.getId(), existing.getEmail(), Map.of("ip", "n/a"));
                }
            } catch (RuntimeException ignored) {
                // auditoria nao deve mascarar o erro original
            }
            throw new InvalidRefreshTokenException();
        }

        User user = userRepository.findById(userId)
                .filter(User::isActive)
                .orElseThrow(InvalidRefreshTokenException::new);
        sessionService.touch(sessionId, user.getTokenVersion());
        return issue(user, sessionId);
    }

    private String encode(User user, String type, Instant issuedAt, long ttlSeconds, String sessionId) {
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.getId())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plusSeconds(ttlSeconds))
                .claim(TOKEN_TYPE_CLAIM, type)
                .claim(ROLES_CLAIM, List.of(user.getRole().name()));
        if (sessionId != null) {
            claims.claim(SESSION_CLAIM, sessionId);
        }
        if (REFRESH_TOKEN_TYPE.equals(type)) {
            claims.claim(TOKEN_VERSION_CLAIM, String.valueOf(user.getTokenVersion()));
        }
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }
}
