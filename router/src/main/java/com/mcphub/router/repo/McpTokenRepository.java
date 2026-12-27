package com.mcphub.router.repo;

import com.mcphub.router.model.McpTokenDocument;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface McpTokenRepository extends MongoRepository<McpTokenDocument, String> {
    Optional<McpTokenDocument> findByTokenHash(String tokenHash);
    List<McpTokenDocument> findByUserIdOrderByCreatedAtDesc(String userId);
    List<McpTokenDocument> findAllByOrderByCreatedAtDesc();
}
