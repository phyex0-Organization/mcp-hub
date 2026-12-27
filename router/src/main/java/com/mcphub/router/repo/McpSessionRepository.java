package com.mcphub.router.repo;

import com.mcphub.router.model.McpSessionDocument;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface McpSessionRepository extends MongoRepository<McpSessionDocument, String> {
}
