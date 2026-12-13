package com.eliascampos.usermanagement.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Codigo de 6 digitos do app autenticador")
public record TwoFactorCodeRequest(
        @Schema(description = "Codigo TOTP de 6 digitos", example = "123456")
        @NotBlank(message = "O codigo e obrigatorio")
        @Pattern(regexp = "\\d{6}", message = "O codigo deve ter 6 digitos")
        String code
) {
}
