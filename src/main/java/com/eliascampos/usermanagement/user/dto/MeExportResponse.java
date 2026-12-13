package com.eliascampos.usermanagement.user.dto;

import com.eliascampos.usermanagement.audit.dto.AuditEventResponse;
import com.eliascampos.usermanagement.user.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(description = "Exportacao dos dados da conta do usuario autenticado. Nao inclui segredos nem hashes.")
public record MeExportResponse(

        @Schema(description = "Momento da exportacao (ISO-8601)", example = "2026-12-11T00:00:00Z")
        Instant exportedAt,

        @Schema(description = "Perfil da conta")
        Profile profile,

        @Schema(description = "Eventos de auditoria recentes em que o usuario e o alvo ou o autor (ate 50)")
        List<AuditEventResponse> auditEvents

) {

    public MeExportResponse {
        auditEvents = auditEvents == null ? List.of() : List.copyOf(auditEvents);
    }

    @Schema(description = "Dados de conta do proprio usuario")
    public record Profile(

            @Schema(description = "Id unico do usuario", example = "65f1a2b3c4d5e6f7a8b9c0d1")
            String id,

            @Schema(description = "Nome completo", example = "Maria Silva")
            String name,

            @Schema(description = "E-mail unico", example = "maria.silva@email.com")
            String email,

            @Schema(description = "Papel do usuario: USER ou ADMIN", example = "USER")
            UserRole role,

            @Schema(description = "Se o e-mail do usuario foi verificado", example = "false")
            boolean emailVerified,

            @Schema(description = "Se o segundo fator (TOTP) esta ativo", example = "false")
            boolean twoFactorEnabled,

            @Schema(description = "Se o usuario pode autenticar", example = "true")
            boolean active,

            @Schema(description = "Data de criacao (ISO-8601)", example = "2026-11-20T12:00:00Z")
            Instant createdAt,

            @Schema(description = "Data da ultima atualizacao (ISO-8601)", example = "2026-11-20T12:00:00Z")
            Instant updatedAt

    ) {
    }
}
