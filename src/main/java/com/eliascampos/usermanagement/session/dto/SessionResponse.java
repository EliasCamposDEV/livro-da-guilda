package com.eliascampos.usermanagement.session.dto;

import com.eliascampos.usermanagement.session.UserSession;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Sessao de login ativa do usuario")
public record SessionResponse(
        @Schema(description = "Id da sessao; use para revogar") String id,
        @Schema(description = "User-Agent informado no login") String userAgent,
        @Schema(description = "Endereco IP de origem") String ip,
        @Schema(description = "Quando a sessao comecou") Instant createdAt,
        @Schema(description = "Ultimo uso registrado") Instant lastSeenAt,
        @Schema(description = "A sessao que fez esta requisicao") boolean current) {

    public static SessionResponse from(UserSession session, String currentSessionId) {
        return new SessionResponse(
                session.getId(),
                session.getUserAgent(),
                session.getIp(),
                session.getCreatedAt(),
                session.getLastSeenAt(),
                session.getId().equals(currentSessionId));
    }
}
