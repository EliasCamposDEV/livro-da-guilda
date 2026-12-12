package com.eliascampos.usermanagement.security;

import com.eliascampos.usermanagement.exception.BusinessRuleException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Aplica a politica de senha configuravel (comprimento minimo e regras de composicao).
 *
 * <p>Os limites duros de BCrypt (8 a 72 caracteres) sao sempre respeitados; a configuracao
 * pode endurecer a politica, nunca afrouxar abaixo do piso de 8 nem acima do teto de 72.
 * As regras de composicao (maiuscula, minuscula, digito, caractere especial) vem desligadas
 * por padrao para preservar o comportamento anterior.</p>
 */
@Component
public class PasswordPolicyService {

    private final int minLength;
    private final int maxLength;
    private final boolean requireUppercase;
    private final boolean requireLowercase;
    private final boolean requireDigit;
    private final boolean requireSpecial;

    public PasswordPolicyService(
            @Value("${app.security.password-policy.min-length:8}") int minLength,
            @Value("${app.security.password-policy.max-length:72}") int maxLength,
            @Value("${app.security.password-policy.require-uppercase:false}") boolean requireUppercase,
            @Value("${app.security.password-policy.require-lowercase:false}") boolean requireLowercase,
            @Value("${app.security.password-policy.require-digit:false}") boolean requireDigit,
            @Value("${app.security.password-policy.require-special:false}") boolean requireSpecial) {
        this.minLength = Math.max(8, Math.min(minLength, 72));
        this.maxLength = Math.min(72, Math.max(maxLength, this.minLength));
        this.requireUppercase = requireUppercase;
        this.requireLowercase = requireLowercase;
        this.requireDigit = requireDigit;
        this.requireSpecial = requireSpecial;
    }

    public int minLength() {
        return minLength;
    }

    public int maxLength() {
        return maxLength;
    }

    /**
     * Valida a senha em texto puro. Nulo/vazio fica a cargo do {@code @NotBlank} do DTO.
     *
     * @throws BusinessRuleException quando a senha nao atende a politica
     */
    public void validate(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            return;
        }
        if (rawPassword.length() < minLength) {
            throw new BusinessRuleException(
                    "A senha deve ter pelo menos " + minLength + " caracteres");
        }
        if (rawPassword.length() > maxLength) {
            throw new BusinessRuleException(
                    "A senha deve ter no maximo " + maxLength + " caracteres");
        }

        List<String> missing = new ArrayList<>();
        if (requireUppercase && rawPassword.chars().noneMatch(Character::isUpperCase)) {
            missing.add("uma letra maiuscula");
        }
        if (requireLowercase && rawPassword.chars().noneMatch(Character::isLowerCase)) {
            missing.add("uma letra minuscula");
        }
        if (requireDigit && rawPassword.chars().noneMatch(Character::isDigit)) {
            missing.add("um numero");
        }
        if (requireSpecial && rawPassword.chars().allMatch(Character::isLetterOrDigit)) {
            missing.add("um caractere especial");
        }
        if (!missing.isEmpty()) {
            throw new BusinessRuleException(
                    "A senha deve conter " + String.join(", ", missing));
        }
    }
}
