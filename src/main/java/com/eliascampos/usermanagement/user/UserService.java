package com.eliascampos.usermanagement.user;

import com.eliascampos.usermanagement.auth.EmailVerificationService;
import com.eliascampos.usermanagement.audit.AuditAction;
import com.eliascampos.usermanagement.audit.AuditService;
import com.eliascampos.usermanagement.audit.dto.AuditEventResponse;
import com.eliascampos.usermanagement.exception.DuplicateEmailException;
import com.eliascampos.usermanagement.exception.InvalidPasswordException;
import com.eliascampos.usermanagement.exception.ResourceNotFoundException;
import com.eliascampos.usermanagement.security.PasswordHistoryService;
import com.eliascampos.usermanagement.security.PasswordPolicyService;
import com.eliascampos.usermanagement.user.dto.ChangeEmailRequest;
import com.eliascampos.usermanagement.user.dto.ChangePasswordRequest;
import com.eliascampos.usermanagement.user.dto.MeExportResponse;
import com.eliascampos.usermanagement.user.dto.PageResponse;
import com.eliascampos.usermanagement.user.dto.UserRequest;
import com.eliascampos.usermanagement.user.dto.UserResponse;
import com.eliascampos.usermanagement.user.dto.UserStatusRequest;
import com.eliascampos.usermanagement.user.dto.UserUpdateRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.core.Authentication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private static final String ANONYMIZED_NAME = "Usuario removido";
    private static final String ANONYMIZED_EMAIL_PREFIX = "deleted+";
    private static final String ANONYMIZED_EMAIL_DOMAIN = "@anon.invalid";

    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final EmailVerificationService emailVerificationService;
    private final PasswordPolicyService passwordPolicy;
    private final PasswordHistoryService passwordHistory;
    private final com.eliascampos.usermanagement.session.SessionService sessionService;

    public UserService(UserRepository userRepository, MongoTemplate mongoTemplate,
                       PasswordEncoder passwordEncoder, AuditService auditService,
                       EmailVerificationService emailVerificationService,
                       PasswordPolicyService passwordPolicy,
                       PasswordHistoryService passwordHistory,
                       com.eliascampos.usermanagement.session.SessionService sessionService) {
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.emailVerificationService = emailVerificationService;
        this.passwordPolicy = passwordPolicy;
        this.passwordHistory = passwordHistory;
        this.sessionService = sessionService;
    }

    public UserResponse create(UserRequest request) {
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException(email);
        }

        passwordPolicy.validate(request.password());
        User user = new User(request.name().trim(), email, request.role(),
                passwordEncoder.encode(request.password()));
        try {
            User saved = userRepository.save(user);
            auditService.record(AuditAction.USER_CREATED, saved, Map.of(
                    "name", saved.getName(),
                    "email", saved.getEmail(),
                    "role", saved.getRole().name()
            ));
            try {
                // Verificacao de e-mail e melhor esforco: nao impede o cadastro.
                emailVerificationService.issueFor(saved);
            } catch (RuntimeException ex) {
                log.error("Falha ao iniciar verificacao de e-mail para usuario {}", saved.getId(), ex);
            }
            return UserResponse.from(saved);
        } catch (DuplicateKeyException ex) {
            throw new DuplicateEmailException(email);
        }
    }

    public UserResponse findById(String id) {
        return UserResponse.from(findEntityById(id));
    }

    public MeExportResponse exportAccount(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario autenticado nao encontrado"));
        return new MeExportResponse(
                Instant.now(),
                new MeExportResponse.Profile(
                        user.getId(),
                        user.getName(),
                        user.getEmail(),
                        user.getRole(),
                        user.isEmailVerified(),
                        user.isTwoFactorEnabled(),
                        user.isActive(),
                        user.getCreatedAt(),
                        user.getUpdatedAt()),
                auditService.findForUser(user.getId(), null, null, null, null, 50)
                        .content().stream().map(AuditEventResponse::from).toList());
    }

    public PageResponse<UserResponse> findAll(String search, UserRole role, Boolean active, Pageable pageable) {
        // Limita a ordenacao a campos indexados e seguros, evitando sort por
        // campos sensiveis (ex.: passwordHash) ou full scan em campos sem indice.
        // O nome publico `name` usa o campo indexado `nameNormalized`.
        Map<String, String> sortFields = Map.of(
                "name", "nameNormalized",
                "email", "email",
                "role", "role",
                "active", "active",
                "createdAt", "createdAt",
                "updatedAt", "updatedAt"
        );
        java.util.List<Sort.Order> safeOrders = pageable.getSort().stream()
                .filter(order -> sortFields.containsKey(order.getProperty()))
                .map(order -> new Sort.Order(order.getDirection(), sortFields.get(order.getProperty())))
                .toList();
        Sort safeSort = safeOrders.isEmpty() ? Sort.unsorted() : Sort.by(safeOrders);
        Pageable safePageable = PageRequest.of(
                pageable.getPageNumber(), pageable.getPageSize(), safeSort
        );

        List<Criteria> filters = new ArrayList<>();

        if (StringUtils.hasText(search)) {
            // Ambos os campos sao normalizados, entao a regex ancorada usa indice.
            String term = search.trim().toLowerCase(Locale.ROOT);
            String regex = "^" + Pattern.quote(term);
            filters.add(new Criteria().orOperator(
                    Criteria.where("nameNormalized").regex(regex),
                    Criteria.where("email").regex(regex)
            ));
        }
        if (role != null) {
            filters.add(Criteria.where("role").is(role.name()));
        }
        if (active != null) {
            filters.add(Criteria.where("active").is(active));
        }

        Criteria criteria = filters.isEmpty()
                ? new Criteria()
                : new Criteria().andOperator(filters.toArray(Criteria[]::new));

        long total = mongoTemplate.count(new Query(criteria), User.class);
        List<User> users = mongoTemplate.find(new Query(criteria).with(safePageable), User.class);

        Page<UserResponse> page = new PageImpl<>(
                users.stream().map(UserResponse::from).toList(),
                pageable,
                total
        );
        return PageResponse.from(page);
    }

    public synchronized UserResponse update(String id, UserUpdateRequest request) {
        User user = findEntityById(id);
        String email = normalizeEmail(request.email());

        if (userRepository.existsByEmailAndIdNot(email, id)) {
            throw new DuplicateEmailException(email);
        }

        String oldName = user.getName();
        String oldEmail = user.getEmail();
        UserRole oldRole = user.getRole();

        if (user.getRole() == UserRole.ADMIN && request.role() != UserRole.ADMIN
                && user.isActive() && countActiveAdmins() <= 1) {
            throw new com.eliascampos.usermanagement.exception.BusinessRuleException(
                    "Nao e possivel rebaixar o ultimo administrador ativo");
        }

        user.update(request.name().trim(), email, request.role());
        if (!oldEmail.equals(email)) {
            // O token foi enviado para o e-mail antigo: nao deve continuar valendo.
            user.clearPasswordReset();
        }
        if (oldRole != request.role()) {
            // Mudanca de papel invalida refresh tokens antigos.
            user.rotateTokenVersion();
        }
        try {
            User saved = userRepository.save(user);
            auditService.record(AuditAction.USER_UPDATED, saved, Map.of(
                    "name", Map.of("from", oldName, "to", saved.getName()),
                    "email", Map.of("from", oldEmail, "to", saved.getEmail()),
                    "role", Map.of("from", oldRole.name(), "to", saved.getRole().name())
            ));
            return UserResponse.from(saved);
        } catch (DuplicateKeyException ex) {
            throw new DuplicateEmailException(email);
        }
    }

    public synchronized UserResponse changeStatus(String id, UserStatusRequest request) {
        User user = findEntityById(id);

        // Evita auto-desativacao e lockout do ultimo ADMIN.
        if (!request.active()) {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getName() != null && auth.getName().equals(user.getId())) {
                throw new com.eliascampos.usermanagement.exception.BusinessRuleException("Nao e possivel desativar o proprio usuario");
            }
            if (user.getRole() == UserRole.ADMIN && countActiveAdmins() <= 1) {
                throw new com.eliascampos.usermanagement.exception.BusinessRuleException("Nao e possivel desativar o ultimo administrador ativo");
            }
        }

        boolean oldActive = user.isActive();
        user.changeStatus(request.active());
        if (!request.active()) {
            user.rotateTokenVersion();
        }
        User saved = userRepository.save(user);
        auditService.record(AuditAction.USER_STATUS_CHANGED, saved, Map.of(
                "active", Map.of("from", oldActive, "to", saved.isActive())
        ));
        return UserResponse.from(saved);
    }

    public synchronized void anonymizeAccount(String userId) {
        User user = findEntityById(userId);
        String anonymizedEmail = anonymizedEmailFor(user.getId());

        if (!user.isActive() && anonymizedEmail.equals(user.getEmail())) {
            // Ja anonimizado: repetir a remocao nao muda nem registra de novo.
            return;
        }

        // BCrypt de uma senha aleatoria que nao e guardada: nenhuma senha original volta a validar.
        String invalidPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
        user.anonymize(ANONYMIZED_NAME, anonymizedEmail, invalidPasswordHash);
        User saved = userRepository.save(user);
        sessionService.deleteAll(saved.getId());

        auditService.record(AuditAction.USER_DELETED, saved, Map.of(
                "userId", saved.getId(),
                "source", "SELF_SERVICE"
        ));
    }

    public synchronized void delete(String id) {
        User user = findEntityById(id);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getName() != null && auth.getName().equals(user.getId())) {
            throw new com.eliascampos.usermanagement.exception.BusinessRuleException("Nao e possivel excluir o proprio usuario");
        }
        if (user.getRole() == UserRole.ADMIN && user.isActive() && countActiveAdmins() <= 1) {
            throw new com.eliascampos.usermanagement.exception.BusinessRuleException("Nao e possivel excluir o ultimo administrador ativo");
        }

        userRepository.delete(user);
        sessionService.deleteAll(user.getId());
        auditService.record(AuditAction.USER_DELETED, user, Map.of(
                "name", user.getName(),
                "email", user.getEmail(),
                "role", user.getRole().name()
        ));
    }

    public void onSuccessfulLogin(User user) {
        user.rotateTokenVersion();
        userRepository.save(user);
    }

    public void changePassword(String userId, ChangePasswordRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario autenticado nao encontrado"));

        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new InvalidPasswordException();
        }

        passwordPolicy.validate(request.newPassword());
        passwordHistory.assertNotReused(request.newPassword(), user.getPasswordHash(),
                user.getPreviousPasswordHashes());
        user.changePassword(passwordEncoder.encode(request.newPassword()), passwordHistory.historyLength());
        // Qualquer refresh token anterior deixa de valer: a senha mudou.
        user.rotateTokenVersion();
        User saved = userRepository.save(user);
        auditService.record(AuditAction.PASSWORD_CHANGED, saved, Map.of(
                "email", saved.getEmail()
        ));
    }

    public void changeEmail(String userId, ChangeEmailRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario autenticado nao encontrado"));

        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new InvalidPasswordException();
        }

        String newEmail = normalizeEmail(request.newEmail());
        if (newEmail.equals(user.getEmail())) {
            return;
        }
        if (userRepository.existsByEmailAndIdNot(newEmail, userId)) {
            throw new DuplicateEmailException(newEmail);
        }

        String oldEmail = user.getEmail();
        user.changeEmail(newEmail);
        // Troca de e-mail invalida refresh tokens: volta a exigir login com o novo endereco.
        User saved = userRepository.save(user);
        try {
            // Verificacao do endereco novo e melhor esforco: nao bloqueia a troca.
            emailVerificationService.issueFor(saved);
        } catch (RuntimeException ex) {
            log.error("Falha ao iniciar verificacao do novo e-mail do usuario {}", saved.getId(), ex);
        }
        auditService.record(AuditAction.EMAIL_CHANGED, saved, Map.of(
                "email", Map.of("from", oldEmail, "to", saved.getEmail())
        ));
    }

    public void logout(String userId, boolean rotateVersion) {
        userRepository.findById(userId).ifPresent(user -> {
            if (!rotateVersion) {
                return;
            }
            user.rotateTokenVersion();
            User saved = userRepository.save(user);
            auditService.record(AuditAction.USER_LOGGED_OUT, saved, Map.of(
                    "email", saved.getEmail()
            ));
        });
    }

    private User findEntityById(String id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Usuario nao encontrado para o id " + id));
    }

    private long countActiveAdmins() {
        org.springframework.data.mongodb.core.query.Criteria criteria =
                org.springframework.data.mongodb.core.query.Criteria.where("role").is(UserRole.ADMIN.name())
                        .and("active").is(true);
        return mongoTemplate.count(new org.springframework.data.mongodb.core.query.Query(criteria), User.class);
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String anonymizedEmailFor(String userId) {
        return ANONYMIZED_EMAIL_PREFIX + userId + ANONYMIZED_EMAIL_DOMAIN;
    }
}
