package com.mcphub.router.repo;

import com.mcphub.router.model.ToolProfileDocument;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ToolProfileRepository extends MongoRepository<ToolProfileDocument, String> {
}
