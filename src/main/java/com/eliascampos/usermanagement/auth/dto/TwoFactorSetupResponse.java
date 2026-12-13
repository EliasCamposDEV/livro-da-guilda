package com.eliascampos.usermanagement.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Dados para configurar o app autenticador. O segredo so aparece aqui.")
public record TwoFactorSetupResponse(
        @Schema(description = "Segredo TOTP em base32", example = "JBSWY3DPEHPK3PXP")
        String secret,

        @Schema(description = "URI otpauth:// para gerar o QR code",
                example = "otpauth://totp/Livro%20da%20Guilda:maria@email.com?secret=JBSW...&issuer=Livro%20da%20Guilda")
        String otpauthUri
) {
}
