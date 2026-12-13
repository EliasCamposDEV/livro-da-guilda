package com.eliascampos.usermanagement.security;

import com.eliascampos.usermanagement.exception.BusinessRuleException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordHistoryServiceTest {

    private final PasswordEncoder encoder = new BCryptPasswordEncoder();

    @Test
    void rejectsCurrentPassword() {
        PasswordHistoryService service = new PasswordHistoryService(encoder, 3);
        assertThatThrownBy(() -> service.assertNotReused("atual1", encoder.encode("atual1"), List.of()))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("senha atual");
    }

    @Test
    void rejectsPasswordFromHistory() {
        PasswordHistoryService service = new PasswordHistoryService(encoder, 3);
        List<String> previous = List.of(encoder.encode("antiga1"), encoder.encode("antiga2"));
        assertThatThrownBy(() -> service.assertNotReused("antiga2", encoder.encode("atual1"), previous))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("recente");
    }

    @Test
    void acceptsUnusedPassword() {
        PasswordHistoryService service = new PasswordHistoryService(encoder, 3);
        List<String> previous = List.of(encoder.encode("antiga1"));
        assertThatCode(() -> service.assertNotReused("inédita1", encoder.encode("atual1"), previous))
                .doesNotThrowAnyException();
    }

    @Test
    void disabledWhenHistoryLengthIsZero() {
        PasswordHistoryService service = new PasswordHistoryService(encoder, 0);
        assertThatCode(() -> service.assertNotReused("atual1", encoder.encode("atual1"), List.of()))
                .doesNotThrowAnyException();
    }
}
