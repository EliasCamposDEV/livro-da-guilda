package com.eliascampos.usermanagement.session;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface UserSessionRepository extends MongoRepository<UserSession, String> {

    List<UserSession> findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(String userId);

    List<UserSession> findByUserId(String userId);

    long deleteByUserId(String userId);

    Optional<UserSession> findByIdAndUserId(String id, String userId);
}
