package com.mcphub.router.controller;

import com.mcphub.router.model.UserDocument;
import com.mcphub.router.repo.UserRepository;
import com.mcphub.router.service.CryptoService;
import com.mcphub.router.service.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final UserRepository userRepo;
    private final CryptoService crypto;
    private final JwtService jwt;

    public AuthController(UserRepository userRepo, CryptoService crypto, JwtService jwt) {
        this.userRepo = userRepo;
        this.crypto = crypto;
        this.jwt = jwt;
    }

    public record LoginReq(String username, String password) {}

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginReq body) {
        UserDocument user = userRepo.findByUsernameAndActiveTrue(body.username())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials"));
        if (!crypto.verifyPassword(body.password(), user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        String token = jwt.issue(user.getId(), user.getUsername(), user.getRole());
        return Map.of(
                "access_token", token,
                "token_type", "bearer",
                "user", Map.of(
                        "username", user.getUsername(),
                        "role", user.getRole(),
                        "workspace_id", user.getWorkspaceId() != null ? user.getWorkspaceId() : user.getUsername()
                )
        );
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal UserDocument user) {
        Map<String, Object> llm = new LinkedHashMap<>();
        if (user.getLlmEnv() != null) {
            llm.put("provider", user.getLlmEnv().getProvider());
            llm.put("base_url", user.getLlmEnv().getBaseUrl());
            llm.put("model", user.getLlmEnv().getModel());
            llm.put("has_api_key", user.getLlmEnv().getApiKeyEnc() != null);
            llm.put("extra_env", user.getLlmEnv().getExtraEnv());
        }
        return Map.of(
                "id", user.getId(),
                "username", user.getUsername(),
                "role", user.getRole(),
                "workspace_id", user.getWorkspaceId() != null ? user.getWorkspaceId() : user.getUsername(),
                "llm_env", llm
        );
    }

    @GetMapping("/me/env-setup")
    public Map<String, Object> envSetup(@AuthenticationPrincipal UserDocument user) {
        Map<String, String> exports = new LinkedHashMap<>();
        if (user.getLlmEnv() != null) {
            var env = user.getLlmEnv();
            if (env.getBaseUrl() != null && !env.getBaseUrl().isBlank()) exports.put("LLM_BASE_URL", env.getBaseUrl());
            if (env.getModel() != null && !env.getModel().isBlank()) exports.put("LLM_MODEL", env.getModel());
            String key = crypto.decrypt(env.getApiKeyEnc());
            if (key != null && !key.isBlank()) exports.put("LLM_API_KEY", key);
            if (env.getExtraEnv() != null) exports.putAll(env.getExtraEnv());
        }
        StringBuilder sb = new StringBuilder();
        exports.forEach((k, v) -> sb.append("export ").append(k).append("=\"").append(v).append("\"\n"));
        return Map.of("exports", exports, "shell_snippet", sb.toString().trim());
    }
}
