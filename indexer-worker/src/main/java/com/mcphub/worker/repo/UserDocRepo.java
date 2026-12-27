package com.mcphub.worker.repo;

import com.mcphub.worker.model.UserDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface UserDocRepo extends MongoRepository<UserDoc, String> {
    Optional<UserDoc> findByUsernameAndActiveTrue(String username);
    List<UserDoc> findByActiveTrue();
}
