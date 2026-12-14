package com.eliascampos.usermanagement.user;

import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditEvent;
import com.eliascampos.usermanagement.audit.AuditService;
import com.eliascampos.usermanagement.audit.dto.AuditEventResponse;
import com.eliascampos.usermanagement.audit.dto.CursorPage;
import com.eliascampos.usermanagement.auth.TwoFactorService;
import com.eliascampos.usermanagement.auth.dto.TwoFactorCodeRequest;
import com.eliascampos.usermanagement.auth.dto.TwoFactorSetupResponse;
import com.eliascampos.usermanagement.exception.ApiError;
import com.eliascampos.usermanagement.exception.ResourceNotFoundException;
import com.eliascampos.usermanagement.security.JwtService;
import com.eliascampos.usermanagement.user.dto.ChangeEmailRequest;
import com.eliascampos.usermanagement.user.dto.ChangePasswordRequest;
import com.eliascampos.usermanagement.user.dto.MeExportResponse;
import com.eliascampos.usermanagement.session.SessionService;
import com.eliascampos.usermanagement.session.dto.SessionResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@Tag(name = "Conta", description = "Operações do usuário autenticado sobre si mesmo.")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping(value = "/api/v1/me", produces = "application/json")
public class MeController {

    private final UserService userService;
    private final AuditService auditService;
    private final TwoFactorService twoFactorService;
    private final SessionService sessionService;

    public MeController(UserService userService, AuditService auditService, TwoFactorService twoFactorService,
                        SessionService sessionService) {
        this.userService = userService;
        this.auditService = auditService;
        this.twoFactorService = twoFactorService;
        this.sessionService = sessionService;
    }

    @Operation(summary = "Exporta os dados da conta do usuário autenticado",
            description = "Retorna uma copia JSON dos dados de conta do proprio usuario autenticado. "
                    + "Nao inclui senha, hashes, tokens internos ou dados de outros usuarios. "
                    + "Escopo atual: perfil de conta; resposta com `Cache-Control: no-store`.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Dados de conta exportados",
                    headers = @io.swagger.v3.oas.annotations.headers.Header(
                            name = HttpHeaders.CACHE_CONTROL, description = "no-store"),
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = MeExportResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "404", description = "Usuário autenticado não encontrado",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @GetMapping("/export")
    public ResponseEntity<MeExportResponse> export(Authentication authentication) {
        MeExportResponse body = userService.exportAccount(authentication.getName());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @Operation(summary = "Lista os eventos de auditoria do proprio usuario",
            description = "Eventos em que o usuario autenticado e o alvo ou o autor. "
                    + "Paginacao por cursor, igual ao /api/v1/audit, mas limitada ao proprio usuario.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Pagina de eventos com nextCursor"),
            @ApiResponse(responseCode = "400", description = "Cursor ou limit invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @GetMapping("/audit")
    public ResponseEntity<CursorPage<AuditEventResponse>> myAudit(
            @RequestParam(required = false) AuditAction action,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            Authentication authentication) {
        CursorPage<AuditEvent> page = auditService.findForUser(
                authentication.getName(), action, from, to, cursor, limit);
        return ResponseEntity.ok(new CursorPage<>(
                page.content().stream().map(AuditEventResponse::from).toList(),
                page.nextCursor()));
    }

    @Operation(summary = "Troca a senha do usuário autenticado",
            description = "Exige a senha atual. Rotaciona o refresh token: todos os refresh tokens anteriores deixam de valer.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Senha alterada"),
            @ApiResponse(responseCode = "400", description = "Senha atual incorreta ou nova senha inválida",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403",
                    description = "Na demo pública, escrita retorna 403 READ_ONLY_DEMO",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PutMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@Valid @RequestBody ChangePasswordRequest request, Authentication authentication) {
        userService.changePassword(authentication.getName(), request);
    }

    @Operation(summary = "Troca o e-mail do usuario autenticado",
            description = "Exige a senha atual. O novo e-mail volta ao estado nao verificado e um token de "
                    + "confirmacao e enviado para ele. Invalida refresh tokens anteriores: e preciso entrar de novo. "
                    + "Se a verificacao de e-mail estiver obrigatoria, o login fica bloqueado ate confirmar o endereco novo.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "E-mail alterado; nova verificacao pendente"),
            @ApiResponse(responseCode = "400", description = "Senha atual incorreta ou e-mail invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "409", description = "E-mail ja em uso",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403",
                    description = "Na demo publica, escrita retorna 403 READ_ONLY_DEMO",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PutMapping("/email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeEmail(@Valid @RequestBody ChangeEmailRequest request, Authentication authentication) {
        userService.changeEmail(authentication.getName(), request);
    }

    @Operation(summary = "Exclui a conta do usuário autenticado por anonimização",
            description = "Anonimiza nome e e-mail, remove verificação e redefinição pendentes, inativa a conta, "
                    + "substitui a senha por um hash impossível de autenticar e invalida tokens. "
                    + "A linha da conta e a auditoria são preservadas; o papel não muda.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Conta anonimizada; token atual deixa de valer"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403",
                    description = "Na demo pública, escrita retorna 403 READ_ONLY_DEMO",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication authentication) {
        userService.anonymizeAccount(authentication.getName());
    }

    @Operation(summary = "Lista as sessoes de login ativas",
            description = "Mostra as sessoes de onde a conta ainda pode renovar o token, com aparelho, IP, "
                    + "inicio, ultimo uso e qual delas fez esta requisicao. Sessoes revogadas ou barradas "
                    + "por troca de senha nao aparecem.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Lista de sessoes ativas"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @GetMapping("/sessions")
    public java.util.List<SessionResponse> sessions(Authentication authentication) {
        String current = currentSessionId(authentication);
        return sessionService.listActive(authentication.getName()).stream()
                .map(session -> SessionResponse.from(session, current))
                .toList();
    }

    @Operation(summary = "Revoga uma sessao de login",
            description = "Marca a sessao como revogada: o refresh token dela para de funcionar na hora. "
                    + "O access token ja emitido continua valendo ate expirar (1 h). Para encerrar a propria "
                    + "sessao atual, use o id dela na lista.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Sessao revogada"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403", description = "Na demo publica, escrita retorna 403 READ_ONLY_DEMO",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "404", description = "Sessao nao encontrada para este usuario",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeSession(@PathVariable String id, Authentication authentication) {
        if (!sessionService.revoke(authentication.getName(), id)) {
            throw new ResourceNotFoundException("Sessao nao encontrada");
        }
        auditService.record(AuditAction.SESSION_REVOKED, authentication.getName(),
                userService.findById(authentication.getName()).email(),
                java.util.Map.of("sessionId", id));
    }

    private static String currentSessionId(Authentication authentication) {
        if (authentication != null && authentication.getDetails() instanceof org.springframework.security.oauth2.jwt.Jwt jwt) {
            return jwt.getClaimAsString(JwtService.SESSION_CLAIM);
        }
        return null;
    }

    @Operation(summary = "Inicia a configuracao do segundo fator (TOTP)",
            description = "Gera um segredo pendente e devolve o segredo e a URI otpauth:// para o QR code. "
                    + "O 2FA so passa a valer depois de /me/2fa/enable com um codigo valido. "
                    + "Se ja estiver ativo, responde 400: desative antes.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Segredo pendente gerado"),
            @ApiResponse(responseCode = "400", description = "2FA ja ativo",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/2fa/setup")
    public TwoFactorSetupResponse setupTwoFactor(Authentication authentication) {
        TwoFactorService.SetupResult result = twoFactorService.setup(authentication.getName());
        return new TwoFactorSetupResponse(result.secret(), result.otpauthUri());
    }

    @Operation(summary = "Ativa o segundo fator confirmando um codigo",
            description = "Valida o codigo TOTP do segredo pendente e passa a exigi-lo no login.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "2FA ativado"),
            @ApiResponse(responseCode = "400", description = "Sem setup pendente ou 2FA ja ativo",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Codigo invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/2fa/enable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void enableTwoFactor(@Valid @RequestBody TwoFactorCodeRequest request, Authentication authentication) {
        twoFactorService.enable(authentication.getName(), request.code());
    }

    @Operation(summary = "Desativa o segundo fator confirmando um codigo",
            description = "Exige um codigo TOTP valido. O segredo e descartado.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "2FA desativado"),
            @ApiResponse(responseCode = "400", description = "2FA nao esta ativo",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Codigo invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/2fa/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableTwoFactor(@Valid @RequestBody TwoFactorCodeRequest request, Authentication authentication) {
        twoFactorService.disable(authentication.getName(), request.code());
    }
}
