package com.mcphub.router.controller;

import com.mcphub.router.config.HubProperties;
import com.mcphub.router.model.AuditLogDocument;
import com.mcphub.router.model.McpTokenDocument;
import com.mcphub.router.model.UserDocument;
import com.mcphub.router.repo.AuditLogRepository;
import com.mcphub.router.repo.McpTokenRepository;
import com.mcphub.router.repo.ToolProfileRepository;
import com.mcphub.router.repo.UserRepository;
import com.mcphub.router.service.CryptoService;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api/me")
public class UserWorkspaceController {
    private static final Set<String> ALLOWED_DOC_EXTS = Set.of(".pdf", ".docx", ".md", ".markdown", ".txt");

    private final UserRepository userRepo;
    private final McpTokenRepository tokenRepo;
    private final ToolProfileRepository profileRepo;
    private final AuditLogRepository auditRepo;
    private final CryptoService crypto;
    private final HubProperties props;
    private final RestClient restClient = RestClient.create();

    public UserWorkspaceController(
            UserRepository userRepo,
            McpTokenRepository tokenRepo,
            ToolProfileRepository profileRepo,
            AuditLogRepository auditRepo,
            CryptoService crypto,
            HubProperties props
    ) {
        this.userRepo = userRepo;
        this.tokenRepo = tokenRepo;
        this.profileRepo = profileRepo;
        this.auditRepo = auditRepo;
        this.crypto = crypto;
        this.props = props;
    }

    private String workspaceOf(UserDocument u) {
        return u.getWorkspaceId() != null && !u.getWorkspaceId().isBlank() ? u.getWorkspaceId() : u.getUsername();
    }

    // ---------- Connections (Git & Nexus/JFrog Credentials) ----------
    public record GitConnReq(String id, String provider, String baseUrl, String username, String secret) {}
    public record RegistryConnReq(String id, String provider, String type, String url, String username, String secret, List<String> includeGroups) {}

    @GetMapping("/connections")
    public Map<String, Object> getConnections(@AuthenticationPrincipal UserDocument user) {
        var gitList = user.getConnections().getGit().stream().map(g -> Map.<String, Object>of(
                "id", g.getId(), "provider", g.getProvider(), "base_url", g.getBaseUrl(),
                "username", g.getUsername() != null ? g.getUsername() : "", "has_secret", g.getSecretEnc() != null
        )).toList();
        var regList = user.getConnections().getRegistries().stream().map(r -> Map.<String, Object>of(
                "id", r.getId(), "provider", r.getProvider(), "type", r.getType(), "url", r.getUrl(),
                "username", r.getUsername() != null ? r.getUsername() : "", "has_secret", r.getSecretEnc() != null,
                "include_groups", r.getIncludeGroups()
        )).toList();
        return Map.of("git", gitList, "registries", regList);
    }

    @PostMapping("/connections/git")
    public Map<String, Object> saveGitConnection(@AuthenticationPrincipal UserDocument user, @RequestBody GitConnReq req) {
        var list = user.getConnections().getGit();
        list.removeIf(c -> c.getId().equals(req.id()));
        var gc = new UserDocument.GitConnection();
        gc.setId(req.id());
        gc.setProvider(req.provider());
        gc.setBaseUrl(req.baseUrl().replaceAll("/+$", ""));
        gc.setUsername(req.username());
        gc.setSecretEnc(crypto.encrypt(req.secret()));
        list.add(gc);
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        return Map.of("id", req.id(), "status", "saved");
    }

    @PostMapping("/connections/registry")
    public Map<String, Object> saveRegistryConnection(@AuthenticationPrincipal UserDocument user, @RequestBody RegistryConnReq req) {
        var list = user.getConnections().getRegistries();
        list.removeIf(c -> c.getId().equals(req.id()));
        var rc = new UserDocument.RegistryConnection();
        rc.setId(req.id());
        rc.setProvider(req.provider());
        rc.setType(req.type());
        rc.setUrl(req.url());
        rc.setUsername(req.username());
        rc.setSecretEnc(crypto.encrypt(req.secret()));
        rc.setIncludeGroups(req.includeGroups() != null ? req.includeGroups() : List.of());
        list.add(rc);
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        return Map.of("id", req.id(), "status", "saved");
    }

    // ---------- Git Repo Discovery + Prefix Filter + JGit Branches ----------
    public record DiscoverGitReq(String connectionId, String orgOrProject, String prefixFilter) {}

    @PostMapping("/git/discover")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> discoverGitRepos(
            @AuthenticationPrincipal UserDocument user,
            @RequestBody DiscoverGitReq req
    ) {
        var conn = user.getConnections().getGit().stream()
                .filter(c -> c.getId().equals(req.connectionId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Git connection not found"));

        String secret = crypto.decrypt(conn.getSecretEnc());
        String base = conn.getBaseUrl();
        String provider = conn.getProvider().toLowerCase();
        List<Map<String, Object>> rawRepos = new ArrayList<>();

        if ("github".equals(provider)) {
            String url = (req.orgOrProject() != null && !req.orgOrProject().isBlank())
                    ? base + "/orgs/" + req.orgOrProject() + "/repos?per_page=100"
                    : base + "/user/repos?per_page=100";
            List<Map<String, Object>> resp = restClient.get().uri(url)
                    .header("Authorization", "Bearer " + secret)
                    .retrieve().body(List.class);
            if (resp != null) {
                for (var item : resp) {
                    rawRepos.add(Map.of(
                            "repo_name", String.valueOf(item.get("name")),
                            "clone_url", String.valueOf(item.get("clone_url")),
                            "default_branch", String.valueOf(item.getOrDefault("default_branch", "main"))
                    ));
                }
            }
        } else if ("gitlab".equals(provider)) {
            String url = (req.orgOrProject() != null && !req.orgOrProject().isBlank())
                    ? base + "/api/v4/groups/" + req.orgOrProject() + "/projects?per_page=100"
                    : base + "/api/v4/projects?membership=true&per_page=100";
            List<Map<String, Object>> resp = restClient.get().uri(url)
                    .header("PRIVATE-TOKEN", secret != null ? secret : "")
                    .retrieve().body(List.class);
            if (resp != null) {
                for (var item : resp) {
                    rawRepos.add(Map.of(
                            "repo_name", String.valueOf(item.get("path")),
                            "clone_url", String.valueOf(item.get("http_url_to_repo")),
                            "default_branch", String.valueOf(item.getOrDefault("default_branch", "main"))
                    ));
                }
            }
        } else if ("bitbucket".equals(provider)) {
            String url = (req.orgOrProject() != null && !req.orgOrProject().isBlank())
                    ? base + "/rest/api/1.0/projects/" + req.orgOrProject() + "/repos?limit=100"
                    : base + "/rest/api/1.0/repos?limit=100";
            Map<String, Object> resp = restClient.get().uri(url)
                    .header("Authorization", "Bearer " + secret)
                    .retrieve().body(Map.class);
            if (resp != null && resp.get("values") instanceof List<?> vals) {
                for (Object v : vals) {
                    if (v instanceof Map<?, ?> item) {
                        String cloneUrl = "";
                        if (item.get("links") instanceof Map<?, ?> links && links.get("clone") instanceof List<?> clones) {
                            for (Object c : clones) {
                                if (c instanceof Map<?, ?> cm && "http".equals(cm.get("name"))) {
                                    cloneUrl = String.valueOf(cm.get("href"));
                                }
                            }
                        }
                        rawRepos.add(Map.of(
                                "repo_name", String.valueOf(item.get("slug")),
                                "clone_url", cloneUrl,
                                "default_branch", "main"
                        ));
                    }
                }
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported provider: " + provider);
        }

        String prefix = req.prefixFilter() != null ? req.prefixFilter().trim().toLowerCase() : "";
        return rawRepos.stream()
                .filter(r -> prefix.isEmpty() || String.valueOf(r.get("repo_name")).toLowerCase().startsWith(prefix))
                .toList();
    }

    @PostMapping("/git/branches")
    public List<String> listRemoteBranches(@AuthenticationPrincipal UserDocument user, @RequestBody Map<String, String> body) {
        String connId = body.get("connection_id");
        String cloneUrl = body.get("clone_url");
        var conn = user.getConnections().getGit().stream()
                .filter(c -> c.getId().equals(connId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Git connection not found"));
        String secret = crypto.decrypt(conn.getSecretEnc());
        String gitUser = conn.getUsername() != null && !conn.getUsername().isBlank() ? conn.getUsername() : "x-access-token";

        try {
            Collection<Ref> refs = Git.lsRemoteRepository()
                    .setRemote(cloneUrl)
                    .setHeads(true)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider(gitUser, secret != null ? secret : ""))
                    .call();
            return refs.stream().map(r -> r.getName().replace("refs/heads/", "")).sorted().toList();
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "JGit lsRemote failed: " + e.getMessage());
        }
    }

    @GetMapping("/git/repos")
    public List<UserDocument.GitRepoEntry> getSelectedRepos(@AuthenticationPrincipal UserDocument user) {
        return user.getSources().getGitRepos();
    }

    @PutMapping("/git/repos")
    public Map<String, Object> saveSelectedRepos(
            @AuthenticationPrincipal UserDocument user,
            @RequestBody List<UserDocument.GitRepoEntry> repos
    ) {
        user.getSources().setGitRepos(repos);
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        return Map.of("saved_count", repos.size());
    }

    // ---------- Docs Directories, Upload & Indexer Trigger ----------
    @PutMapping("/docs/dirs")
    public Map<String, Object> saveDocDirs(@AuthenticationPrincipal UserDocument user, @RequestBody List<String> dirs) {
        user.getSources().setDocDirs(dirs);
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        return Map.of("doc_dirs", dirs);
    }

    @PostMapping("/docs/upload")
    public Map<String, Object> uploadDoc(
            @AuthenticationPrincipal UserDocument user,
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "") String techTag
    ) throws Exception {
        String filename = Path.of(Objects.requireNonNullElse(file.getOriginalFilename(), "doc.md")).getFileName().toString();
        String ext = filename.contains(".") ? filename.substring(filename.lastIndexOf('.')).toLowerCase() : "";
        if (!ALLOWED_DOC_EXTS.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported file type: " + filename);
        }

        String ws = workspaceOf(user);
        Path destDir = Path.of(props.fileserverRoot(), "mcp-hub", ws, "documents");
        Files.createDirectories(destDir);
        Path dest = destDir.resolve(filename);
        Files.write(dest, file.getBytes());

        boolean indexed = false;
        try {
            Map<?, ?> res = restClient.post()
                    .uri(props.indexerWorkerUrl() + "/jobs/index-doc/" + user.getUsername())
                    .body(Map.of("filePath", dest.toString(), "techTag", techTag))
                    .retrieve().body(Map.class);
            indexed = res != null && Boolean.TRUE.equals(res.get("updated"));
        } catch (Exception ignored) {}

        return Map.of("path", dest.toString(), "workspace_id", ws, "indexed", indexed);
    }

    @PostMapping("/sync")
    public Map<?, ?> triggerMySync(@AuthenticationPrincipal UserDocument user) {
        return restClient.post()
                .uri(props.indexerWorkerUrl() + "/jobs/sync-user/" + user.getUsername())
                .retrieve().body(Map.class);
    }

    // ---------- Personal MCP API Keys ----------
    public record CreateTokenReq(String name, String profileName, Integer expiresDays) {}

    @GetMapping("/tokens")
    public List<Map<String, Object>> listMyTokens(@AuthenticationPrincipal UserDocument user) {
        return tokenRepo.findByUserIdOrderByCreatedAtDesc(user.getId()).stream().map(t -> Map.<String, Object>of(
                "id", t.getId(),
                "name", t.getName(),
                "token_prefix", t.getTokenPrefix(),
                "profile_name", t.getProfileName(),
                "revoked_at", t.getRevokedAt() != null ? t.getRevokedAt().toString() : "",
                "created_at", t.getCreatedAt().toString()
        )).toList();
    }

    @PostMapping("/tokens")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createMyToken(@AuthenticationPrincipal UserDocument user, @RequestBody CreateTokenReq req) {
        String profile = (req.profileName() != null && !req.profileName().isBlank()) ? req.profileName() : "backend-dev";
        if (!profileRepo.existsById(profile)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Profile not found: " + profile);
        }
        String ws = workspaceOf(user);
        String raw = crypto.generateApiKey(ws);

        McpTokenDocument tok = new McpTokenDocument();
        tok.setName(req.name() != null && !req.name().isBlank() ? req.name() : "ide-agent");
        tok.setTokenHash(crypto.sha256Hex(raw));
        tok.setTokenPrefix(raw.substring(0, Math.min(16, raw.length())));
        tok.setUserId(user.getId());
        tok.setUsername(user.getUsername());
        tok.setWorkspaceId(ws);
        tok.setProfileName(profile);
        if (req.expiresDays() != null && req.expiresDays() > 0) {
            tok.setExpiresAt(Instant.now().plus(req.expiresDays(), ChronoUnit.DAYS));
        }
        McpTokenDocument saved = tokenRepo.save(tok);

        Map<String, Object> mcpConfig = Map.of("mcpServers", Map.of("mcp-hub", Map.of(
                "type", "http",
                "url", props.mcpPublicUrl(),
                "headers", Map.of("Authorization", "Bearer " + raw)
        )));

        return Map.of("id", saved.getId(), "token", raw, "token_prefix", saved.getTokenPrefix(), "mcp_config", mcpConfig);
    }

    @PostMapping("/tokens/{id}/revoke")
    public Map<String, Object> revokeMyToken(@AuthenticationPrincipal UserDocument user, @PathVariable String id) {
        McpTokenDocument tok = tokenRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Token not found"));
        if (!"admin".equals(user.getRole()) && !tok.getUserId().equals(user.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Forbidden");
        }
        tok.setRevokedAt(Instant.now());
        tokenRepo.save(tok);
        return Map.of("id", id, "revoked", true);
    }

    // ---------- Personal LLM Env & Audit ----------
    public record LlmEnvReq(String provider, String baseUrl, String model, String apiKey, Map<String, String> extraEnv) {}

    @PutMapping("/llm-env")
    public Map<String, Object> updateLlmEnv(@AuthenticationPrincipal UserDocument user, @RequestBody LlmEnvReq req) {
        var env = user.getLlmEnv() != null ? user.getLlmEnv() : new UserDocument.LlmEnv();
        if (req.provider() != null) env.setProvider(req.provider());
        env.setBaseUrl(req.baseUrl());
        env.setModel(req.model());
        if (req.apiKey() != null) env.setApiKeyEnc(crypto.encrypt(req.apiKey()));
        if (req.extraEnv() != null) env.setExtraEnv(req.extraEnv());
        user.setLlmEnv(env);
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        return Map.of("status", "updated");
    }

    @GetMapping("/audit")
    public List<AuditLogDocument> myAudit(
            @AuthenticationPrincipal UserDocument user,
            @RequestParam(defaultValue = "30") int limit
    ) {
        return auditRepo.findByUserIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(0, Math.min(limit, 200)));
    }
}
