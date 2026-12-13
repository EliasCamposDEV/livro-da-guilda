package com.eliascampos.usermanagement.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Resposta do login quando a conta exige segundo fator")
public record TwoFactorChallengeResponse(
        @Schema(description = "Indica que a senha foi aceita e falta o codigo do app autenticador", example = "true")
        boolean twoFactorRequired,

        @Schema(description = "Desafio de curta duracao a enviar junto com o codigo em /auth/2fa")
        String challengeToken,

        @Schema(description = "Validade do desafio em segundos", example = "300")
        long expiresIn
) {
}
