package com.eliascampos.usermanagement.security;

import com.eliascampos.usermanagement.exception.BusinessRuleException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Evita reutilizacao das ultimas senhas. O tamanho do historico e configuravel em
 * {@code app.security.password-policy.history-length} (padrao 3; 0 desliga a checagem).
 */
@Component
public class PasswordHistoryService {

    private final PasswordEncoder passwordEncoder;
    private final int historyLength;

    public PasswordHistoryService(
            PasswordEncoder passwordEncoder,
            @Value("${app.security.password-policy.history-length:3}") int historyLength) {
        this.passwordEncoder = passwordEncoder;
        this.historyLength = Math.max(0, historyLength);
    }

    public int historyLength() {
        return historyLength;
    }

    /**
     * Rejeita a nova senha se ela coincidir com a atual ou com uma das anteriores.
     *
     * @throws BusinessRuleException quando a senha repete uma recente
     */
    public void assertNotReused(String rawPassword, String currentHash, List<String> previousHashes) {
        if (historyLength <= 0 || rawPassword == null) {
            return;
        }
        if (currentHash != null && passwordEncoder.matches(rawPassword, currentHash)) {
            throw new BusinessRuleException("A nova senha deve ser diferente da senha atual");
        }
        if (previousHashes != null) {
            for (String hash : previousHashes) {
                if (hash != null && passwordEncoder.matches(rawPassword, hash)) {
                    throw new BusinessRuleException("A nova senha nao pode repetir uma senha recente");
                }
            }
        }
    }
}
