package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditService;
import com.eliascampos.usermanagement.exception.BusinessRuleException;
import com.eliascampos.usermanagement.exception.ResourceNotFoundException;
import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

@Service
public class TwoFactorService {

    public record SetupResult(String secret, String otpauthUri) {
    }

    private final UserRepository userRepository;
    private final TotpService totpService;
    private final AuditService auditService;
    private final Clock clock;

    public TwoFactorService(UserRepository userRepository, TotpService totpService,
                            AuditService auditService, Clock clock) {
        this.userRepository = userRepository;
        this.totpService = totpService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** Gera um segredo pendente e devolve o que o app autenticador precisa. Ainda nao ativa. */
    public SetupResult setup(String userId) {
        User user = load(userId);
        if (user.isTwoFactorEnabled()) {
            throw new BusinessRuleException("2FA ja esta ativo; desative antes de gerar um novo segredo");
        }
        String secret = totpService.generateSecret();
        user.startTwoFactorSetup(secret);
        userRepository.save(user);
        return new SetupResult(secret, totpService.otpauthUri(user.getEmail(), secret));
    }

    /** Confirma o codigo do segredo pendente e passa a exigir 2FA no login. */
    public void enable(String userId, String code) {
        User user = load(userId);
        if (user.isTwoFactorEnabled()) {
            throw new BusinessRuleException("2FA ja esta ativo");
        }
        if (user.getTotpSecret() == null) {
            throw new BusinessRuleException("Inicie a configuracao do 2FA antes de ativar");
        }
        if (!totpService.verify(user.getTotpSecret(), code, clock.instant())) {
            auditService.record(AuditAction.TWO_FACTOR_FAILED, user, Map.of("action", "enable"));
            throw new InvalidTwoFactorException();
        }
        user.enableTwoFactor();
        auditService.record(AuditAction.TWO_FACTOR_ENABLED, userRepository.save(user), Map.of());
    }

    /** Confere um codigo e remove o segundo fator. */
    public void disable(String userId, String code) {
        User user = load(userId);
        if (!user.isTwoFactorEnabled()) {
            throw new BusinessRuleException("2FA nao esta ativo");
        }
        if (!totpService.verify(user.getTotpSecret(), code, clock.instant())) {
            auditService.record(AuditAction.TWO_FACTOR_FAILED, user, Map.of("action", "disable"));
            throw new InvalidTwoFactorException();
        }
        user.disableTwoFactor();
        auditService.record(AuditAction.TWO_FACTOR_DISABLED, userRepository.save(user), Map.of());
    }

    /** Usado no segundo passo do login: valida o codigo contra o segredo ativo. */
    public void verifyForLogin(User user, String code) {
        if (!user.isTwoFactorEnabled() || user.getTotpSecret() == null) {
            throw new InvalidTwoFactorException();
        }
        if (!totpService.verify(user.getTotpSecret(), code, Instant.now(clock))) {
            auditService.record(AuditAction.TWO_FACTOR_FAILED, user, Map.of("action", "login"));
            throw new InvalidTwoFactorException();
        }
    }

    private User load(String userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario nao encontrado para o id " + userId));
    }
}
