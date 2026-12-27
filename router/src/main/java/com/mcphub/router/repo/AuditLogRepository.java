package com.mcphub.router.repo;

import com.mcphub.router.model.AuditLogDocument;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface AuditLogRepository extends MongoRepository<AuditLogDocument, String> {
    List<AuditLogDocument> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);
    List<AuditLogDocument> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
