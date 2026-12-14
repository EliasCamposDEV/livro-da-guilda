package com.eliascampos.usermanagement.security;

import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

@Configuration
public class SecurityConfig {

    private static final String ROLES_CLAIM = "roles";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper,
                                                   com.eliascampos.usermanagement.user.UserRepository userRepository,
                                                  @Value("${app.cors.allowed-origins:}") String allowedOrigins)
            throws Exception {
        configureCors(http, allowedOrigins);
        return http
                // API stateless autenticada por token: nao ha sessao nem formulario para proteger com CSRF.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // "/" so existe no perfil demo (DemoLandingController): redireciona para o Swagger.
                        .requestMatchers("/", "/auth/login", "/auth/2fa", "/auth/refresh",
                                "/auth/forgot-password", "/auth/reset-password",
                                "/auth/verify-email", "/api/v1/auth/verify-email",
                                "/swagger-custom.css").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html",
                                "/actuator/health/**").permitAll()
                        .requestMatchers("/api/v1/users/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/audit", "/api/v1/audit/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter(userRepository)))
                        .authenticationEntryPoint((request, response, ex) -> writeProblem(objectMapper, request,
                                response, HttpStatus.UNAUTHORIZED, "Nao autenticado",
                                "Informe um token Bearer valido", "UNAUTHORIZED"))
                        .accessDeniedHandler((request, response, ex) -> writeProblem(objectMapper, request,
                                response, HttpStatus.FORBIDDEN, "Acesso negado",
                                "O token nao tem permissao para este recurso", "ACCESS_DENIED")))
                .build();
    }

    @Bean
    public JwtEncoder jwtEncoder(@Value("${app.security.jwt.secret}") String secret) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(secret.getBytes(StandardCharsets.UTF_8)));
    }

    @Bean
    @Primary
    public JwtDecoder jwtDecoder(@Value("${app.security.jwt.secret}") String secret,
                                 @Value("${app.security.jwt.issuer}") String issuer) {
        return tokenDecoder(secret, issuer, JwtService.ACCESS_TOKEN_TYPE);
    }

    @Bean
    @Qualifier("refreshTokenDecoder")
    public JwtDecoder refreshTokenDecoder(@Value("${app.security.jwt.secret}") String secret,
                                          @Value("${app.security.jwt.issuer}") String issuer) {
        return tokenDecoder(secret, issuer, JwtService.REFRESH_TOKEN_TYPE);
    }

    @Bean
    @Qualifier("twoFactorTokenDecoder")
    public JwtDecoder twoFactorTokenDecoder(@Value("${app.security.jwt.secret}") String secret,
                                            @Value("${app.security.jwt.issuer}") String issuer) {
        return tokenDecoder(secret, issuer, JwtService.TWO_FACTOR_TOKEN_TYPE);
    }

    // Cada decoder aceita apenas o seu tipo de token: um refresh token nao vale como access token.
    private JwtDecoder tokenDecoder(String secret, String issuer, String expectedType) {
        SecretKey key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<>(JwtService.TOKEN_TYPE_CLAIM, expectedType::equals)));
        return decoder;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AppUserDetailsService userDetailsService,
                                                       PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }

    // CORS so entra em cena quando app.cors.allowed-origins tem origens configuradas.
    private void configureCors(HttpSecurity http, String allowedOrigins) throws Exception {
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
        if (origins.isEmpty()) {
            return;
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
        http.cors(cors -> cors.configurationSource(request -> config));
    }

    private org.springframework.core.convert.converter.Converter<org.springframework.security.oauth2.jwt.Jwt, org.springframework.security.authentication.AbstractAuthenticationToken> jwtAuthenticationConverter(com.eliascampos.usermanagement.user.UserRepository userRepository) {
        return jwt -> {
            String userId = jwt.getSubject();
            com.eliascampos.usermanagement.user.User user = userRepository.findById(userId)
                    .orElseThrow(() -> new org.springframework.security.authentication.BadCredentialsException("Token invalido"));
            if (!user.isActive()) {
                throw new org.springframework.security.authentication.DisabledException("Usuario inativo");
            }

            java.util.List<org.springframework.security.core.GrantedAuthority> authorities =
                    java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                            "ROLE_" + user.getRole().name()));

            org.springframework.security.authentication.UsernamePasswordAuthenticationToken authentication =
                    new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                            userId, null, authorities);
            // guarda o JWT para o controller ler claims (ex.: sid da sessao)
            authentication.setDetails(jwt);
            return authentication;
        };
    }

    private void writeProblem(ObjectMapper mapper, HttpServletRequest request, HttpServletResponse response,
                              HttpStatus status, String title, String detail, String code) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("code", code);
        problem.setProperty("timestamp", Instant.now());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), problem);
    }
}
