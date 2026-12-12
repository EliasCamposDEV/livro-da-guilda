package com.eliascampos.usermanagement.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/**
 * Suporte a header Idempotency-Key em operacoes de escrita (tudo que nao e GET/HEAD/OPTIONS).
 * Sem o header, a requisicao segue sem alteracoes. Com o header, a resposta
 * (status + corpo + content-type) e gravada por (escopo, chave) e replays devolvem
 * a resposta gravada sem reprocessar. Mesma chave com corpo diferente: 409 IDEMPOTENCY_KEY_REUSED.
 * Escopo: usuario autenticado (subject do JWT); senao IP + metodo + path. Metodo + path sempre inclusos.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);

    public static final String HEADER = "Idempotency-Key";

    public static final String CODE_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    public static final String CODE_IN_PROGRESS = "IDEMPOTENCY_IN_PROGRESS";

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    // grava apenas 2xx/4xx; 5xx libera retry, demais status nao sao cacheaveis
    private static final int CACHEABLE_MIN = 200;
    private static final int CACHEABLE_MAX = 499;

    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public IdempotencyFilter(IdempotencyService idempotencyService, ObjectMapper objectMapper) {
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
        String key = request.getHeader(HEADER);
        if (SAFE_METHODS.contains(method) || key == null || key.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        String idempotencyKey = key.trim();
        String scopeKey = scopeKey(request, method);
        byte[] requestBody = request.getInputStream().readAllBytes();
        String requestHash = sha256Hex(requestBody);

        IdempotencyService.Lookup lookup = idempotencyService.reserve(scopeKey, idempotencyKey, requestHash);
        switch (lookup.reservation()) {
            case REPLAY -> {
                log.debug("Idempotency-Key replay method={} path={}", method, path(request));
                writeCached(response, lookup.cachedResponse());
                return;
            }
            case KEY_REUSED -> {
                log.debug("Idempotency-Key reused with different body method={} path={}", method, path(request));
                writeProblem(request, response, HttpStatus.CONFLICT,
                        "Chave de idempotencia reutilizada",
                        "Esta Idempotency-Key ja foi usada com um corpo diferente",
                        CODE_KEY_REUSED);
                return;
            }
            case IN_PROGRESS -> {
                log.debug("Idempotency-Key in progress method={} path={}", method, path(request));
                writeProblem(request, response, HttpStatus.CONFLICT,
                        "Requisicao em processamento",
                        "Ja existe uma requisicao com esta Idempotency-Key em processamento",
                        CODE_IN_PROGRESS);
                return;
            }
            case RESERVED -> {
                // segue processando normalmente
            }
        }

        CachedBodyHttpServletRequest cachedRequest = new CachedBodyHttpServletRequest(request, requestBody);
        ContentCachingResponseWrapper cachedResponse = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(cachedRequest, cachedResponse);
        } catch (Exception ex) {
            safeAbort(scopeKey, idempotencyKey);
            throw ex;
        }

        int status = cachedResponse.getStatus();
        boolean cacheable = status >= CACHEABLE_MIN && status <= CACHEABLE_MAX;
        try {
            if (cacheable) {
                String responseBody = new String(cachedResponse.getContentAsByteArray(), StandardCharsets.UTF_8);
                idempotencyService.complete(scopeKey, idempotencyKey, status, cachedResponse.getContentType(),
                        responseBody);
            } else {
                // 5xx nao e gravado: a chave e liberada para permitir retry.
                idempotencyService.abort(scopeKey, idempotencyKey);
            }
        } finally {
            cachedResponse.copyBodyToResponse();
        }
    }

    private void safeAbort(String scopeKey, String idempotencyKey) {
        try {
            idempotencyService.abort(scopeKey, idempotencyKey);
        } catch (RuntimeException ex) {
            log.error("Falha ao liberar chave de idempotencia apos erro", ex);
        }
    }

    private String scopeKey(HttpServletRequest request, String method) {
        String scopeRoot;
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (isAuthenticated(authentication)) {
            scopeRoot = "user:" + authentication.getName();
        } else {
            scopeRoot = "ip:" + clientIp(request);
        }
        return scopeRoot + "|" + method + "|" + path(request);
    }

    private boolean isAuthenticated(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return false;
        }
        String name = authentication.getName();
        return name != null && !name.isBlank();
    }

    private String clientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        return remoteAddr == null || remoteAddr.isBlank() ? "unknown" : remoteAddr;
    }

    private String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null ? "" : uri;
    }

    private String sha256Hex(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content == null ? new byte[0] : content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponivel", ex);
        }
    }

    private void writeCached(HttpServletResponse response, IdempotencyService.CachedResponse cached) throws IOException {
        response.setStatus(cached.status());
        if (cached.contentType() != null && !cached.contentType().isBlank()) {
            response.setContentType(cached.contentType());
        }
        byte[] body = cached.body() == null ? new byte[0] : cached.body().getBytes(StandardCharsets.UTF_8);
        if (body.length > 0) {
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        }
        response.flushBuffer();
    }

    private void writeProblem(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
                              String title, String detail, String code) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(path(request)));
        problem.setProperty("code", code);
        problem.setProperty("timestamp", Instant.now());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    /** Requisicao com corpo ja lido, replayavel para o restante da cadeia. */
    private static final class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyHttpServletRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body == null ? new byte[0] : body.clone();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    // resposta bloqueante: nao ha listener assincrono
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = StandardCharsets.UTF_8;
            if (encoding != null) {
                try {
                    charset = Charset.forName(encoding);
                } catch (IllegalArgumentException ignored) {
                    // mantem UTF-8
                }
            }
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
