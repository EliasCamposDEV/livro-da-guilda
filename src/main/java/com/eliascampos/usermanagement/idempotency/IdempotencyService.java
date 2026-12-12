package com.eliascampos.usermanagement.idempotency;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Persiste chaves Idempotency-Key no MongoDB (multi-instancia, sem servico externo).
 * A reserva e inserida antes de processar; conflitos de insercao unica evitam duplicar efeitos.
 * Requisicoes com 5xx liberam a chave para nova tentativa; demais respostas ficam em cache por 24h.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    public static final Duration TTL = Duration.ofHours(24);

    public enum Reservation {
        RESERVED,
        REPLAY,
        KEY_REUSED,
        IN_PROGRESS
    }

    public record CachedResponse(int status, String contentType, String body) {
    }

    public record Lookup(Reservation reservation, CachedResponse cachedResponse) {
    }

    private static final String SCOPE_KEY = "scopeKey";
    private static final String IDEMPOTENCY_KEY = "idempotencyKey";
    private static final int INSERT_ATTEMPTS = 3;

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    public IdempotencyService(MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /**
     * Tenta reservar {@code (scopeKey, idempotencyKey)}. Se ja existe registro valido,
     * devolve replay/chave reutilizada/em processamento conforme o hash e o status gravados.
     */
    public Lookup reserve(String scopeKey, String idempotencyKey, String requestHash) {
        Instant now = Instant.now(clock);
        Query query = keyQuery(scopeKey, idempotencyKey);

        IdempotencyRecord existing = mongoTemplate.findOne(query, IdempotencyRecord.class, IdempotencyRecord.COLLECTION);
        if (existing != null && expired(existing, now)) {
            mongoTemplate.remove(query, IdempotencyRecord.COLLECTION);
            existing = null;
        }
        if (existing != null) {
            return evaluate(existing, requestHash);
        }

        for (int attempt = 0; attempt < INSERT_ATTEMPTS; attempt++) {
            IdempotencyRecord reservation = new IdempotencyRecord();
            reservation.setScopeKey(scopeKey);
            reservation.setIdempotencyKey(idempotencyKey);
            reservation.setRequestHash(requestHash);
            reservation.setCreatedAt(now);
            reservation.setExpiresAt(now.plus(TTL));
            try {
                mongoTemplate.insert(reservation, IdempotencyRecord.COLLECTION);
                return new Lookup(Reservation.RESERVED, null);
            } catch (DuplicateKeyException ex) {
                // Concorrencia: outra instancia inseriu a mesma chave no mesmo escopo.
                IdempotencyRecord current =
                        mongoTemplate.findOne(query, IdempotencyRecord.class, IdempotencyRecord.COLLECTION);
                if (current != null && expired(current, now)) {
                    mongoTemplate.remove(query, IdempotencyRecord.COLLECTION);
                    continue;
                }
                if (current != null) {
                    return evaluate(current, requestHash);
                }
                // Registro sumiu (outra instancia cancelou); tenta reservar de novo.
            }
        }
        log.warn("Nao foi possivel reservar chave de idempotencia apos {} tentativas", INSERT_ATTEMPTS);
        return new Lookup(Reservation.IN_PROGRESS, null);
    }

    /** Grava a resposta capturada para replay; nao e chamado para status 5xx. */
    public void complete(String scopeKey, String idempotencyKey, int status, String contentType, String body) {
        Update update = new Update()
                .set("status", status)
                .set("contentType", contentType)
                .set("body", body == null ? "" : body);
        mongoTemplate.updateFirst(keyQuery(scopeKey, idempotencyKey), update, IdempotencyRecord.COLLECTION);
    }

    /** Libera a chave (erro 5xx, excecao ou requisicao nao processada) para permitir retry. */
    public void abort(String scopeKey, String idempotencyKey) {
        mongoTemplate.remove(keyQuery(scopeKey, idempotencyKey), IdempotencyRecord.COLLECTION);
    }

    private Lookup evaluate(IdempotencyRecord record, String requestHash) {
        if (!requestHash.equals(record.getRequestHash())) {
            return new Lookup(Reservation.KEY_REUSED, null);
        }
        if (record.getStatus() == null) {
            return new Lookup(Reservation.IN_PROGRESS, null);
        }
        CachedResponse cached = new CachedResponse(
                record.getStatus(),
                record.getContentType(),
                record.getBody() == null ? "" : record.getBody());
        return new Lookup(Reservation.REPLAY, cached);
    }

    private boolean expired(IdempotencyRecord record, Instant now) {
        return record.getExpiresAt() != null && !record.getExpiresAt().isAfter(now);
    }

    private Query keyQuery(String scopeKey, String idempotencyKey) {
        return new Query(Criteria.where(SCOPE_KEY).is(scopeKey).and(IDEMPOTENCY_KEY).is(idempotencyKey));
    }
}
