package com.eliascampos.usermanagement.user.dto;

import com.eliascampos.usermanagement.validation.MaxBytes;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChangeEmailRequest(
        @Schema(description = "Novo e-mail usado no login", example = "maria.silva@email.com")
        @NotBlank(message = "O novo e-mail e obrigatorio")
        @Email(message = "Informe um e-mail valido")
        @Size(max = 160, message = "O e-mail deve ter no maximo 160 caracteres")
        @MaxBytes(160)
        String newEmail,

        @Schema(description = "Senha atual do usuario autenticado", example = "senha12345")
        @NotBlank(message = "A senha atual e obrigatoria")
        String currentPassword
) {
}
