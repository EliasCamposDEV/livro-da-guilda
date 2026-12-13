package com.eliascampos.usermanagement.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Segundo passo do login: desafio de 2FA + codigo do app autenticador")
public record TwoFactorLoginRequest(
        @Schema(description = "challengeToken devolvido por /auth/login")
        @NotBlank(message = "O desafio e obrigatorio")
        String challengeToken,

        @Schema(description = "Codigo TOTP de 6 digitos", example = "123456")
        @NotBlank(message = "O codigo e obrigatorio")
        @Pattern(regexp = "\\d{6}", message = "O codigo deve ter 6 digitos")
        String code
) {
}
