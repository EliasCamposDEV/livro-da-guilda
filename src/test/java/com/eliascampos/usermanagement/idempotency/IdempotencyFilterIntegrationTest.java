package com.eliascampos.usermanagement.idempotency;

import com.eliascampos.usermanagement.user.User;
import com.eliascampos.usermanagement.user.UserRepository;
import com.eliascampos.usermanagement.user.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IdempotencyFilterIntegrationTest {

    private static final String ADMIN_EMAIL = "admin@email.com";
    private static final String ADMIN_PASSWORD = "admin12345";
    private static final String DEFAULT_PASSWORD = "senha12345";
    private static final String USERS_PATH = "/api/v1/users";
    private static final String IDEMPOTENCY_KEY = IdempotencyFilter.HEADER;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        userRepository.deleteAll();
        mongoTemplate.remove(new Query(), IdempotencyRecord.COLLECTION);
        userRepository.save(new User("Admin", ADMIN_EMAIL, UserRole.ADMIN,
                passwordEncoder.encode(ADMIN_PASSWORD)));
        adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    @Test
    void repeatedRequestWithSameKeyReturnsStoredResponseWithoutReprocessing() throws Exception {
        String key = "create-ana-replay";
        String body = createUserBody("Ana Souza", "ana@email.com");

        MvcResult first = postCreate(key, body)
                .andExpect(status().isCreated())
                .andReturn();
        int firstStatus = first.getResponse().getStatus();
        String firstBody = first.getResponse().getContentAsString();
        String firstContentType = first.getResponse().getContentType();
        long usersAfterFirst = userRepository.count();

        MvcResult second = postCreate(key, body)
                .andExpect(status().isCreated())
                .andReturn();

        assertThat(second.getResponse().getStatus()).isEqualTo(firstStatus);
        assertThat(second.getResponse().getContentAsString()).isEqualTo(firstBody);
        assertThat(second.getResponse().getContentType()).isEqualTo(firstContentType);
        assertThat(firstContentType).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(userRepository.count()).isEqualTo(usersAfterFirst);
    }

    @Test
    void repeatedRequestWithSameKeyDoesNotCreateSideEffectsTwice() throws Exception {
        String key = "create-ana-count";
        String body = createUserBody("Ana Souza", "ana@email.com");
        long usersBefore = userRepository.count();

        postCreate(key, body).andExpect(status().isCreated());
        postCreate(key, body).andExpect(status().isCreated());

        assertThat(userRepository.count()).isEqualTo(usersBefore + 1);
        long matchingEmail = userRepository.findAll().stream()
                .filter(user -> "ana@email.com".equals(user.getEmail()))
                .count();
        assertThat(matchingEmail).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyReturnsConflictProblemJson() throws Exception {
        String key = "create-ana-conflict";
        postCreate(key, createUserBody("Ana Souza", "ana@email.com"))
                .andExpect(status().isCreated());

        MvcResult conflict = postCreate(key, createUserBody("Outra Ana", "outra@email.com"))
                .andExpect(status().isConflict())
                .andReturn();

        assertThat(conflict.getResponse().getContentType())
                .contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode problem = readTree(conflict);
        assertThat(problem.get("code").asText()).isEqualTo(IdempotencyFilter.CODE_KEY_REUSED);
        assertThat(problem.get("status").asInt()).isEqualTo(409);
        assertThat(problem.get("timestamp").asText()).isNotBlank();
        // O segundo corpo nao foi processado: nenhum usuario extra foi criado.
        assertThat(userRepository.count()).isEqualTo(2);
    }

    @Test
    void keyScopeIsPerAuthenticatedUser() throws Exception {
        String key = "shared-key-scope";
        String body = createUserBody("Ana Souza", "ana@email.com");
        userRepository.save(new User("Admin Dois", "admin2@email.com", UserRole.ADMIN,
                passwordEncoder.encode(ADMIN_PASSWORD)));
        String otherAdminToken = login("admin2@email.com", ADMIN_PASSWORD);

        postCreateWithToken(adminToken, key, body).andExpect(status().isCreated());
        // Mesma chave + mesmo corpo, outro usuario autenticado: escopo proprio, nao replay.
        postCreateWithToken(otherAdminToken, key, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));
    }

    @Test
    void reservationLifecycleReplayInProgressReusedAbortAndExpiry() {
        String scope = "user:x|POST|/api/v1/users";
        String key = "lifecycle";
        String hash = "hash-a";
        IdempotencyService service = new IdempotencyService(mongoTemplate, java.time.Clock.systemUTC());

        assertThat(service.reserve(scope, key, hash).reservation())
                .isEqualTo(IdempotencyService.Reservation.RESERVED);
        // Reserva inserida antes de processar: mesma chave + mesmo corpo aguarda.
        assertThat(service.reserve(scope, key, hash).reservation())
                .isEqualTo(IdempotencyService.Reservation.IN_PROGRESS);
        // Mesma chave com corpo diferente conflita.
        assertThat(service.reserve(scope, key, "hash-b").reservation())
                .isEqualTo(IdempotencyService.Reservation.KEY_REUSED);
        // TTL de 24h gravado no documento.
        IdempotencyRecord reserved = findByKey(scope, key);
        assertThat(reserved.getCreatedAt()).isNotNull();
        assertThat(reserved.getExpiresAt()).isEqualTo(reserved.getCreatedAt().plus(IdempotencyService.TTL));
        assertThat(IdempotencyService.TTL.toHours()).isEqualTo(24);
        assertThat(reserved.getStatus()).isNull();

        service.complete(scope, key, 201, "application/json", "{}");
        IdempotencyService.Lookup replay = service.reserve(scope, key, hash);
        assertThat(replay.reservation()).isEqualTo(IdempotencyService.Reservation.REPLAY);
        assertThat(replay.cachedResponse().status()).isEqualTo(201);
        assertThat(replay.cachedResponse().contentType()).isEqualTo("application/json");
        assertThat(replay.cachedResponse().body()).isEqualTo("{}");

        // A resposta gravada e removida por abort (5xx/excecao) permite nova tentativa.
        service.abort(scope, key);
        assertThat(service.reserve(scope, key, hash).reservation())
                .isEqualTo(IdempotencyService.Reservation.RESERVED);
        service.abort(scope, key);

        // Registros expirados nao bloqueiam a chave mesmo antes da limpeza TTL do Mongo.
        IdempotencyRecord expired = findExpiredRecord(scope, key, hash);
        mongoTemplate.insert(expired, IdempotencyRecord.COLLECTION);
        assertThat(service.reserve(scope, key, hash).reservation())
                .isEqualTo(IdempotencyService.Reservation.RESERVED);
    }

    private IdempotencyRecord findByKey(String scopeKey, String idempotencyKey) {
        org.springframework.data.mongodb.core.query.Criteria criteria =
                org.springframework.data.mongodb.core.query.Criteria.where("scopeKey").is(scopeKey)
                        .and("idempotencyKey").is(idempotencyKey);
        return mongoTemplate.findOne(new Query(criteria), IdempotencyRecord.class, IdempotencyRecord.COLLECTION);
    }

    private IdempotencyRecord findExpiredRecord(String scopeKey, String idempotencyKey, String hash) {
        IdempotencyRecord record = new IdempotencyRecord();
        record.setScopeKey(scopeKey);
        record.setIdempotencyKey(idempotencyKey);
        record.setRequestHash(hash);
        record.setCreatedAt(java.time.Instant.now().minus(java.time.Duration.ofHours(25)));
        record.setExpiresAt(java.time.Instant.now().minus(java.time.Duration.ofHours(1)));
        return record;
    }

    @Test
    void concurrentRequestsWithSameKeyCreateOnlyOneUser() throws Exception {
        String key = "concurrent-create";
        String body = createUserBody("Ana Souza", "ana@email.com");
        int threads = 4;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(threads);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<MvcResult>> futures = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return postCreate(key, body).andReturn();
                }));
            }
            ready.await();
            start.countDown();
            for (java.util.concurrent.Future<MvcResult> future : futures) {
                MvcResult result = future.get();
                int statusCode = result.getResponse().getStatus();
                String content = result.getResponse().getContentAsString();
                // Ou replay 201 (o vencedor terminou antes), ou 409 IDEMPOTENCY_IN_PROGRESS;
                // nunca conflito de e-mail interno nem erro 5xx nem efeito duplicado.
                if (statusCode == 201) {
                    // ok
                } else {
                    assertThat(statusCode).isEqualTo(409);
                    assertThat(content).contains(IdempotencyFilter.CODE_IN_PROGRESS);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(userRepository.count()).isEqualTo(2); // admin + um unico usuario
        // Depois de concluir, a chave responde replay com a resposta gravada.
        postCreate(key, body).andExpect(status().isCreated());
        assertThat(userRepository.count()).isEqualTo(2);
    }

    @Test
    void migrationCreatesUniqueAndTtlIndexes() {
        var indexOps = mongoTemplate.indexOps(IdempotencyRecord.COLLECTION);
        var indexes = indexOps.getIndexInfo();

        var unique = indexes.stream()
                .filter(info -> info.getName().equals("scopeKey_idempotencyKey_unique"))
                .findFirst();
        assertThat(unique).isPresent();
        assertThat(unique.get().isUnique()).isTrue();
        assertThat(unique.get().getIndexFields()).hasSize(2);

        var ttl = indexes.stream()
                .filter(info -> info.getName().equals("expiresAt_ttl"))
                .findFirst();
        assertThat(ttl).isPresent();
        assertThat(ttl.get().getExpireAfter()).hasValue(java.time.Duration.ZERO);
    }

    @Test
    void requestsWithoutHeaderBehaveNormally() throws Exception {
        String body = createUserBody("Ana Souza", "ana@email.com");
        long usersBefore = userRepository.count();

        postCreate(null, body).andExpect(status().isCreated());
        // Sem header nao ha replay: a segunda tentativa reprocessa e bate na regra de e-mail unico.
        postCreate(null, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));

        assertThat(userRepository.count()).isEqualTo(usersBefore + 1);
    }

    @Test
    void repeatedDeleteWithSameKeyReplaysWithoutReprocessing() throws Exception {
        String key = "delete-ana";
        MvcResult created = postCreate(null, createUserBody("Ana Souza", "ana@email.com"))
                .andExpect(status().isCreated())
                .andReturn();
        String id = readTree(created).get("id").asText();
        long usersBefore = userRepository.count();

        MockHttpServletRequestBuilder deleteReq = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete(USERS_PATH + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .header(IDEMPOTENCY_KEY, key);
        mockMvc.perform(deleteReq).andExpect(status().isNoContent());
        mockMvc.perform(deleteReq).andExpect(status().isNoContent());

        assertThat(userRepository.count()).isEqualTo(usersBefore - 1);
    }

    private ResultActions postCreate(String key, String body) throws Exception {
        return postCreateWithToken(adminToken, key, body);
    }

    private ResultActions postCreateWithToken(String token, String key, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(USERS_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (key != null) {
            request = request.header(IDEMPOTENCY_KEY, key);
        }
        return mockMvc.perform(request);
    }

    private String createUserBody(String name, String email) throws Exception {
        return json(Map.of(
                "name", name,
                "email", email,
                "role", "USER",
                "password", DEFAULT_PASSWORD));
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return readTree(result).get("accessToken").asText();
    }

    private JsonNode readTree(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String json(Map<String, ?> value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
