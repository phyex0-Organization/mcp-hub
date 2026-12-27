package com.mcphub.worker.repo;

import com.mcphub.worker.model.SyncJobDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface SyncJobRepo extends MongoRepository<SyncJobDoc, String> {
}
