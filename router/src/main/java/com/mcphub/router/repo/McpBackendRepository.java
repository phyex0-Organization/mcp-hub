package com.mcphub.router.repo;

import com.mcphub.router.model.McpBackendDocument;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface McpBackendRepository extends MongoRepository<McpBackendDocument, String> {
    List<McpBackendDocument> findByEnabledTrue();
}
