package com.mcphub.router.repo;

import com.mcphub.router.model.UserDocument;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface UserRepository extends MongoRepository<UserDocument, String> {
    Optional<UserDocument> findByUsernameAndActiveTrue(String username);
    Optional<UserDocument> findByUsername(String username);
    boolean existsByUsername(String username);
}
