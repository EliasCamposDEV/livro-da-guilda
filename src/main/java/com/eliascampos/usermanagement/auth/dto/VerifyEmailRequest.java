package com.eliascampos.usermanagement.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record VerifyEmailRequest(
        @Schema(description = "Token de verificacao recebido pelo canal configurado",
                example = "b7Jx0hH9kPq3vY8sT2mN5cR1wA4dF6gL0zXeU7iO")
        @NotBlank(message = "O token e obrigatorio")
        @Size(max = 100, message = "O token deve ter no maximo 100 caracteres")
        String token
) {
}
