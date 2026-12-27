package com.mcphub.router.controller;

import com.mcphub.router.model.AuditLogDocument;
import com.mcphub.router.model.McpBackendDocument;
import com.mcphub.router.model.ToolProfileDocument;
import com.mcphub.router.model.UserDocument;
import com.mcphub.router.repo.AuditLogRepository;
import com.mcphub.router.repo.McpBackendRepository;
import com.mcphub.router.repo.ToolProfileRepository;
import com.mcphub.router.repo.UserRepository;
import com.mcphub.router.service.CryptoService;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final UserRepository userRepo;
    private final McpBackendRepository backendRepo;
    private final ToolProfileRepository profileRepo;
    private final AuditLogRepository auditRepo;
    private final CryptoService crypto;
    private final RestClient restClient = RestClient.builder()
            .requestFactory(new SimpleClientHttpRequestFactory())
            .build();

    public AdminController(
            UserRepository userRepo,
            McpBackendRepository backendRepo,
            ToolProfileRepository profileRepo,
            AuditLogRepository auditRepo,
            CryptoService crypto
    ) {
        this.userRepo = userRepo;
        this.backendRepo = backendRepo;
        this.profileRepo = profileRepo;
        this.auditRepo = auditRepo;
        this.crypto = crypto;
    }

    // ---------- Users ----------
    public record CreateUserReq(String username, String password, String role, String workspaceId) {}

    @GetMapping("/users")
    public List<Map<String, Object>> listUsers() {
        return userRepo.findAll().stream().map(u -> Map.<String, Object>of(
                "id", u.getId(),
                "username", u.getUsername(),
                "role", u.getRole(),
                "workspace_id", u.getWorkspaceId() != null ? u.getWorkspaceId() : u.getUsername(),
                "active", u.isActive(),
                "created_at", u.getCreatedAt()
        )).toList();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createUser(@RequestBody CreateUserReq req) {
        if (userRepo.existsByUsername(req.username())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username already exists");
        }
        UserDocument u = new UserDocument();
        u.setUsername(req.username());
        u.setPasswordHash(crypto.hashPassword(req.password()));
        u.setRole(req.role() != null ? req.role() : "user");
        u.setWorkspaceId(req.workspaceId() != null && !req.workspaceId().isBlank() ? req.workspaceId() : req.username());
        UserDocument saved = userRepo.save(u);
        return Map.of("id", saved.getId(), "username", saved.getUsername(), "role", saved.getRole());
    }

    @DeleteMapping("/users/{username}")
    public Map<String, Object> deactivateUser(@PathVariable String username, @AuthenticationPrincipal UserDocument self) {
        if (self.getUsername().equals(username)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot deactivate yourself");
        }
        UserDocument u = userRepo.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        u.setActive(false);
        u.setUpdatedAt(Instant.now());
        userRepo.save(u);
        return Map.of("username", username, "active", false);
    }

    // ---------- MCP Backends (Admin Only) ----------
    public record BackendReq(String name, String url, boolean enabled, List<String> exposedTools, String bearerToken) {}

    @GetMapping("/backends")
    public List<Map<String, Object>> listBackends() {
        return backendRepo.findAll().stream().map(b -> Map.<String, Object>of(
                "name", b.getName(),
                "url", b.getUrl(),
                "source", b.getSource(),
                "enabled", b.isEnabled(),
                "exposed_tools", b.getExposedTools(),
                "has_auth", b.getAuthTokenEnc() != null
        )).toList();
    }

    @PostMapping("/backends")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> upsertBackend(@RequestBody BackendReq req) {
        McpBackendDocument b = backendRepo.findById(req.name()).orElseGet(McpBackendDocument::new);
        b.setName(req.name());
        b.setUrl(req.url().trim());
        b.setSource(b.getSource() != null ? b.getSource() : "ui");
        b.setEnabled(req.enabled());
        b.setExposedTools(req.exposedTools() != null ? req.exposedTools() : List.of());
        if (req.bearerToken() != null) {
            b.setAuthTokenEnc(req.bearerToken().isBlank() ? null : crypto.encrypt(req.bearerToken()));
        }
        b.setUpdatedAt(Instant.now());
        backendRepo.save(b);
        return Map.of("name", b.getName(), "status", "saved");
    }

    @DeleteMapping("/backends/{name}")
    public Map<String, Object> deleteBackend(@PathVariable String name) {
        if (!backendRepo.existsById(name)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Backend not found");
        }
        backendRepo.deleteById(name);
        return Map.of("name", name, "deleted", true);
    }

    @PostMapping("/backends/{name}/discover")
    @SuppressWarnings("unchecked")
    public Map<String, Object> discoverTools(@PathVariable String name) {
        McpBackendDocument b = backendRepo.findById(name)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Backend not found"));
        var spec = restClient.post().uri(b.getUrl()).contentType(MediaType.APPLICATION_JSON);
        String tok = crypto.decrypt(b.getAuthTokenEnc());
        if (tok != null && !tok.isBlank()) {
            spec = spec.header("Authorization", "Bearer " + tok);
        }
        Map<String, Object> resp = spec
                .body(Map.of("jsonrpc", "2.0", "id", "discover", "method", "tools/list", "params", Map.of()))
                .retrieve()
                .body(Map.class);
        Map<String, Object> result = resp != null ? (Map<String, Object>) resp.get("result") : Map.of();
        Object tools = result != null ? result.get("tools") : List.of();
        return Map.of("name", name, "tools", tools != null ? tools : List.of());
    }

    // ---------- Tool Profiles ----------
    public record ProfileReq(String name, String description, List<String> allowedTools) {}

    @GetMapping("/profiles")
    public List<ToolProfileDocument> listProfiles() {
        return profileRepo.findAll();
    }

    @PostMapping("/profiles")
    public Map<String, Object> upsertProfile(@RequestBody ProfileReq req) {
        ToolProfileDocument p = new ToolProfileDocument();
        p.setName(req.name());
        p.setDescription(req.description());
        p.setAllowedTools(req.allowedTools() != null ? req.allowedTools() : List.of());
        p.setUpdatedAt(Instant.now());
        profileRepo.save(p);
        return Map.of("name", p.getName(), "status", "saved");
    }

    // ---------- System Audit ----------
    @GetMapping("/audit")
    public List<AuditLogDocument> listAllAudit(@RequestParam(defaultValue = "50") int limit) {
        return auditRepo.findAllByOrderByCreatedAtDesc(PageRequest.of(0, Math.min(limit, 500)));
    }
}
