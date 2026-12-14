package com.eliascampos.usermanagement.auth;

import com.eliascampos.usermanagement.auth.dto.ForgotPasswordRequest;
import com.eliascampos.usermanagement.auth.dto.LoginRequest;
import com.eliascampos.usermanagement.auth.dto.RefreshRequest;
import com.eliascampos.usermanagement.auth.dto.ResetPasswordRequest;
import com.eliascampos.usermanagement.auth.dto.TokenResponse;
import com.eliascampos.usermanagement.auth.dto.TwoFactorChallengeResponse;
import com.eliascampos.usermanagement.auth.dto.TwoFactorLoginRequest;
import com.eliascampos.usermanagement.auth.dto.VerifyEmailRequest;
import com.eliascampos.usermanagement.exception.ApiError;
import com.eliascampos.usermanagement.security.AppUserDetails;
import com.eliascampos.usermanagement.security.JwtService;
import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditService;
import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserService;
import com.eliascampos.usermanagement.session.SessionService;
import com.eliascampos.usermanagement.session.UserSession;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Value;

import java.util.Locale;
import java.util.Map;

@Tag(name = "Autenticação", description = "Login, emissão de token, refresh e recuperação de senha")
@RestController
@RequestMapping(value = {"/auth", "/api/v1/auth"}, produces = "application/json")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final UserService userService;
    private final LoginRateLimiter loginRateLimiter;
    private final PasswordResetService passwordResetService;
    private final RefreshRateLimiter refreshRateLimiter;
    private final AuditService auditService;
    private final EmailVerificationService emailVerificationService;
    private final TwoFactorService twoFactorService;
    private final SessionService sessionService;
    private final boolean singleSession;
    private final boolean requireEmailVerification;

    public AuthController(AuthenticationManager authenticationManager, JwtService jwtService,
                          UserService userService, LoginRateLimiter loginRateLimiter,
                          PasswordResetService passwordResetService, RefreshRateLimiter refreshRateLimiter,
                          AuditService auditService,
                          EmailVerificationService emailVerificationService,
                          TwoFactorService twoFactorService,
                          SessionService sessionService,
                          @Value("${app.security.single-session:true}") boolean singleSession,
                          @Value("${app.security.email-verification.require:false}") boolean requireEmailVerification) {
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
        this.userService = userService;
        this.loginRateLimiter = loginRateLimiter;
        this.passwordResetService = passwordResetService;
        this.refreshRateLimiter = refreshRateLimiter;
        this.auditService = auditService;
        this.emailVerificationService = emailVerificationService;
        this.twoFactorService = twoFactorService;
        this.sessionService = sessionService;
        this.singleSession = singleSession;
        this.requireEmailVerification = requireEmailVerification;
    }

    @Operation(summary = "Autentica com e-mail e senha",
            description = "Valida as credenciais e devolve um access token (1 h) e um refresh token (7 dias). "
                    + "Bloqueia após 5 tentativas erradas por e-mail + IP em 15 min (429).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Autenticado com sucesso"),
            @ApiResponse(responseCode = "400", description = "Corpo da requisição inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "E-mail ou senha inválidos",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "429", description = "Muitas tentativas",
                    headers = @Header(name = "Retry-After",
                            description = "Segundos até poder tentar novamente"),
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/login")
    public ResponseEntity<Object> login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String ip = httpRequest.getRemoteAddr() == null ? "unknown" : httpRequest.getRemoteAddr();
        String emailKey = request.email().trim().toLowerCase(Locale.ROOT);
        String key = emailKey + "@" + ip;
        // Serializa por conta: logins do mesmo usuario em IPs diferentes nao devem gerar 409.
        synchronized (loginRateLimiter.lock(emailKey)) {
            try {
                loginRateLimiter.check(key);
                loginRateLimiter.checkIp(ip);
                loginRateLimiter.checkAccount(emailKey);
            } catch (TooManyAttemptsException ex) {
                auditService.recordForActor(AuditAction.RATE_LIMITED, "system", null, emailKey,
                        Map.of("endpoint", "login"));
                throw ex;
            }

            Authentication authentication;
            try {
                authentication = authenticationManager.authenticate(
                        new UsernamePasswordAuthenticationToken(request.email(), request.password()));
            } catch (AuthenticationException ex) {
                loginRateLimiter.recordFailure(key);
                loginRateLimiter.recordFailureIp(ip);
                loginRateLimiter.recordFailureAccount(emailKey);
                auditService.recordForActor(AuditAction.LOGIN_FAILED, "system", null, emailKey,
                        Map.of("reason", ex.getClass().getSimpleName()));
                throw ex;
            }
            Object principalObj = authentication.getPrincipal();
            if (!(principalObj instanceof AppUserDetails principal)) {
                loginRateLimiter.recordFailure(key);
                loginRateLimiter.recordFailureIp(ip);
                loginRateLimiter.recordFailureAccount(emailKey);
                auditService.recordForActor(AuditAction.LOGIN_FAILED, "system", null,
                        emailKey,
                        Map.of("reason", "PRINCIPAL_INVALID"));
                throw new BadCredentialsException("Principal invalido");
            }
            loginRateLimiter.reset(key);
            loginRateLimiter.resetAccount(emailKey);

            if (requireEmailVerification && !principal.getUser().isEmailVerified()) {
                auditService.recordForActor(AuditAction.LOGIN_FAILED, "system", null, emailKey,
                        Map.of("reason", "EMAIL_NOT_VERIFIED"));
                throw new EmailNotVerifiedException();
            }

            // Conta com 2FA: a senha sozinha nao gera tokens. Devolve um desafio curto.
            if (principal.getUser().isTwoFactorEnabled()) {
                String challenge = jwtService.issueTwoFactorChallenge(principal.getUser());
                return ResponseEntity.status(HttpStatus.ACCEPTED)
                        .body(new TwoFactorChallengeResponse(true, challenge, jwtService.twoFactorTtlSeconds()));
            }

            // Um novo login derruba refresh tokens emitidos anteriormente, exceto na demo
            // compartilhada, onde isso invalidaria a sessao dos demais visitantes.
            if (singleSession) {
                userService.onSuccessfulLogin(principal.getUser());
            }
            User current = principal.getUser();
            UserSession session = sessionService.start(current.getId(),
                    httpRequest.getHeader("User-Agent"), ip, current.getTokenVersion());
            return ResponseEntity.ok(jwtService.issue(current, session.getId()));
        }
    }

    @Operation(summary = "Conclui o login com o codigo do segundo fator",
            description = "Troca o desafio devolvido por /auth/login (202) + o codigo TOTP pelos tokens. "
                    + "Rejeita desafio expirado/adulterado ou codigo errado (401) e bloqueia apos 5 erros em 15 min (429).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Autenticado com sucesso"),
            @ApiResponse(responseCode = "400", description = "Corpo da requisicao invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Desafio ou codigo invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "429", description = "Muitas tentativas de codigo",
                    headers = @Header(name = "Retry-After",
                            description = "Segundos ate poder tentar novamente"),
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/2fa")
    public TokenResponse twoFactorLogin(@Valid @RequestBody TwoFactorLoginRequest request,
                                        HttpServletRequest servletRequest) {
        String ip = servletRequest.getRemoteAddr() == null ? "unknown" : servletRequest.getRemoteAddr();
        String key = "2fa:" + ip;
        refreshRateLimiter.check(key);
        User user;
        try {
            user = jwtService.resolveTwoFactorChallenge(request.challengeToken());
        } catch (InvalidTwoFactorException ex) {
            refreshRateLimiter.record(key);
            throw ex;
        }
        try {
            loginRateLimiter.checkTwoFactor(user.getId());
            twoFactorService.verifyForLogin(user, request.code());
        } catch (InvalidTwoFactorException ex) {
            loginRateLimiter.recordFailureTwoFactor(user.getId());
            refreshRateLimiter.record(key);
            throw ex;
        } catch (TooManyAttemptsException ex) {
            refreshRateLimiter.record(key);
            throw ex;
        }
        refreshRateLimiter.record(key);
        loginRateLimiter.resetTwoFactor(user.getId());
        if (singleSession) {
            userService.onSuccessfulLogin(user);
        }
        UserSession session = sessionService.start(user.getId(),
                servletRequest.getHeader("User-Agent"), ip, user.getTokenVersion());
        return jwtService.issue(user, session.getId());
    }

    @Operation(summary = "Invalida os refresh tokens do usuário autenticado",
            description = "Encerra a sessão: o refresh token emitido deixa de valer. Exige access token.")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Sessão encerrada"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(Authentication authentication, HttpServletRequest servletRequest) {
        String ip = servletRequest.getRemoteAddr() == null ? "unknown" : servletRequest.getRemoteAddr();
        refreshRateLimiter.check("logout:" + ip);
        refreshRateLimiter.record("logout:" + ip);
        String sessionId = sessionIdOf(authentication);
        if (sessionId != null) {
            sessionService.revoke(authentication.getName(), sessionId);
        }
        userService.logout(authentication.getName(), singleSession);
    }

    /** Id da sessao carregado no access token, quando presente. */
    private static String sessionIdOf(Authentication authentication) {
        if (authentication != null && authentication.getDetails() instanceof org.springframework.security.oauth2.jwt.Jwt jwt) {
            return jwt.getClaimAsString(JwtService.SESSION_CLAIM);
        }
        return null;
    }

    @Operation(summary = "Troca o refresh token por um novo access token",
            description = "Use quando o access token expirar. O refresh é rotativo: cada uso devolve um par novo e invalida o anterior.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Novo par de tokens"),
            @ApiResponse(responseCode = "400", description = "Corpo da requisição inválido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "401", description = "Refresh token inválido ou expirado",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest servletRequest) {
        String key = "refresh:" + (servletRequest.getRemoteAddr() == null ? "unknown" : servletRequest.getRemoteAddr());
        refreshRateLimiter.check(key);
        try {
            TokenResponse response = jwtService.refresh(request.refreshToken(), singleSession);
            refreshRateLimiter.record(key);
            return response;
        } catch (RuntimeException ex) {
            refreshRateLimiter.record(key);
            throw ex;
        }
    }

    @Operation(summary = "Verifica o e-mail com o token",
            description = "Consome um token de verificacao valido e marca o e-mail como verificado.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "E-mail verificado"),
            @ApiResponse(responseCode = "400", description = "Corpo invalido ou token invalido/expirado",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/verify-email")
    public Map<String, Boolean> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        emailVerificationService.verify(request.token());
        return Map.of("verified", true);
    }

    @Operation(summary = "Reenvia a verificacao de e-mail",
            description = "Gera um novo token para o usuario autenticado, invalidando o anterior. Nao devolve o token.")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Verificacao reenviada"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/resend-verification")
    @ResponseStatus(HttpStatus.OK)
    public void resendVerification(Authentication authentication) {
        emailVerificationService.resend(authentication.getName());
    }

    @Operation(summary = "Solicita a redefinicao de senha",
            description = "Gera um token de uso unico e entrega pelo canal configurado. "
                    + "Responde 204 mesmo para e-mail inexistente ou inativo, para nao revelar cadastros. "
                    + "Na demo publica retorna 403 READ_ONLY_DEMO.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Solicitacao processada"),
            @ApiResponse(responseCode = "400", description = "Corpo da requisicao invalido",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403", description = "Demo somente leitura",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "429", description = "Muitas solicitacoes de recuperacao",
                    headers = @Header(name = "Retry-After",
                            description = "Segundos até poder tentar novamente"),
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "503", description = "Canal de entrega indisponivel",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void forgotPassword(@Valid @RequestBody ForgotPasswordRequest request,
                               HttpServletRequest httpRequest) {
        passwordResetService.requestReset(request.email(), httpRequest.getRemoteAddr());
    }

    @Operation(summary = "Redefine a senha com o token",
            description = "Troca a senha, invalida refresh tokens anteriores e consome o token. "
                    + "Nao devolve tokens de acesso. Na demo publica retorna 403 READ_ONLY_DEMO.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Senha redefinida"),
            @ApiResponse(responseCode = "400", description = "Corpo invalido ou token invalido/expirado",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class))),
            @ApiResponse(responseCode = "403", description = "Demo somente leitura",
                    content = @Content(mediaType = "application/problem+json",
                            schema = @Schema(implementation = ApiError.class)))
    })
    @PostMapping("/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        passwordResetService.resetPassword(request.token(), request.newPassword());
    }
}
