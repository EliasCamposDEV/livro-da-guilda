package com.eliascampos.usermanagement.idempotency;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Indices da colecao idempotency_keys.
 * Unique em (scopeKey, idempotencyKey) para nao duplicar efeito entre instancias;
 * TTL em expiresAt com expiracao imediata (o documento ja grava expiresAt = createdAt + 24h).
 * createIndex e idempotente, por isso pode rodar em cada subida.
 */
@Component
public class IdempotencyIndexMigration implements ApplicationRunner {

    private final MongoTemplate mongoTemplate;

    public IdempotencyIndexMigration(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        mongoTemplate.indexOps(IdempotencyRecord.COLLECTION).createIndex(
                new Index().on("scopeKey", Sort.Direction.ASC).on("idempotencyKey", Sort.Direction.ASC)
                        .unique().named("scopeKey_idempotencyKey_unique"));
        mongoTemplate.indexOps(IdempotencyRecord.COLLECTION).createIndex(
                new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO).named("expiresAt_ttl"));
    }
}
