package com.eliascampos.usermanagement.session;

import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Registro de sessoes de login. O refresh token referencia a sessao pelo id,
 * entao revogar a sessao invalida o refresh correspondente.
 */
@Service
public class SessionService {

    private final UserSessionRepository repository;
    private final com.eliascampos.usermanagement.user.UserRepository userRepository;

    public SessionService(UserSessionRepository repository,
                          com.eliascampos.usermanagement.user.UserRepository userRepository) {
        this.repository = repository;
        this.userRepository = userRepository;
    }

    /** Cria a sessao de um login concluido. */
    public UserSession start(String userId, String userAgent, String ip, int tokenVersion) {
        return repository.save(new UserSession(userId, userAgent, ip, tokenVersion));
    }

    /** Sessao existe, e do usuario e nao foi revogada. */
    public boolean isUsable(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        return repository.findByIdAndUserId(sessionId, userId)
                .filter(session -> !session.isRevoked())
                .isPresent();
    }

    /** Atualiza o ultimo uso e acompanha a versao do token apos a rotacao. */
    public void touch(String sessionId, int tokenVersion) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        repository.findById(sessionId).ifPresent(session -> {
            if (!session.isRevoked()) {
                session.touch(tokenVersion);
                repository.save(session);
            }
        });
    }

    /**
     * Sessoes que o usuario ainda pode usar: nao revogadas e na mesma versao de token
     * atual. Uma troca de senha sobe a versao e some da lista, porque o refresh morreu.
     */
    public List<UserSession> listActive(String userId) {
        int currentTokenVersion = userRepository.findById(userId)
                .map(com.eliascampos.usermanagement.user.User::getTokenVersion)
                .orElse(-1);
        return repository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(userId).stream()
                .filter(session -> session.getTokenVersionAtIssue() == currentTokenVersion)
                .toList();
    }

    /** Revoga uma sessao do usuario. Devolve false se nao existir ou nao for dele. */
    public boolean revoke(String userId, String sessionId) {
        return repository.findByIdAndUserId(sessionId, userId)
                .map(session -> {
                    session.revoke();
                    repository.save(session);
                    return true;
                })
                .orElse(false);
    }

    /** Revoga todas as sessoes do usuario (troca de senha, anonimizacao). */
    public void revokeAll(String userId) {
        List<UserSession> sessions = repository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(userId);
        for (UserSession session : sessions) {
            session.revoke();
        }
        repository.saveAll(sessions);
    }

    /** Apaga o historico de sessoes do usuario (anonimizacao/exclusao). */
    public void deleteAll(String userId) {
        repository.deleteByUserId(userId);
    }
}
