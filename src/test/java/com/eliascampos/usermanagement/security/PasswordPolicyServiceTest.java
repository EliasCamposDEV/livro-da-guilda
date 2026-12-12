package com.eliascampos.usermanagement.security;

import com.eliascampos.usermanagement.exception.BusinessRuleException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyServiceTest {

    private static PasswordPolicyService policy(int min, int max, boolean upper, boolean lower,
                                                boolean digit, boolean special) {
        return new PasswordPolicyService(min, max, upper, lower, digit, special);
    }

    @Test
    void defaultPolicyAcceptsEightCharacters() {
        PasswordPolicyService policy = policy(8, 72, false, false, false, false);
        assertThatCode(() -> policy.validate("12345678")).doesNotThrowAnyException();
    }

    @Test
    void rejectsPasswordShorterThanMinimum() {
        PasswordPolicyService policy = policy(12, 72, false, false, false, false);
        assertThatThrownBy(() -> policy.validate("curta123"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("pelo menos 12");
    }

    @Test
    void rejectsPasswordLongerThanMaximum() {
        PasswordPolicyService policy = policy(8, 20, false, false, false, false);
        assertThatThrownBy(() -> policy.validate("a".repeat(21)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("no maximo 20");
    }

    @Test
    void enforcesCompositionRulesWhenEnabled() {
        PasswordPolicyService policy = policy(8, 72, true, true, true, true);
        assertThatThrownBy(() -> policy.validate("abcdefgh"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("maiuscula")
                .hasMessageContaining("numero")
                .hasMessageContaining("especial");
        assertThatCode(() -> policy.validate("Abcdef1!"))
                .doesNotThrowAnyException();
    }

    @Test
    void ignoresNullAndBlankToLeaveToValidation() {
        PasswordPolicyService policy = policy(8, 72, true, true, true, true);
        assertThatCode(() -> policy.validate(null)).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate("  ")).doesNotThrowAnyException();
    }

    @Test
    void clampsMinimumToBcryptFloorAndMaximumToCeiling() {
        PasswordPolicyService loose = policy(1, 200, false, false, false, false);
        assertThat(loose.minLength()).isEqualTo(8);
        assertThat(loose.maxLength()).isEqualTo(72);
    }
}
