package com.mcphub.router.controller;

import com.mcphub.router.model.*;
import com.mcphub.router.repo.*;
import com.mcphub.router.service.CryptoService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;

@RestController
public class McpGatewayController {
    private final McpTokenRepository tokenRepo;
    private final UserRepository userRepo;
    private final ToolProfileRepository profileRepo;
    private final McpBackendRepository backendRepo;
    private final McpSessionRepository sessionRepo;
    private final AuditLogRepository auditRepo;
    private final CryptoService crypto;
    private final RestClient restClient = RestClient.builder()
            .requestFactory(new SimpleClientHttpRequestFactory())
            .build();

    public McpGatewayController(
            McpTokenRepository tokenRepo,
            UserRepository userRepo,
            ToolProfileRepository profileRepo,
            McpBackendRepository backendRepo,
            McpSessionRepository sessionRepo,
            AuditLogRepository auditRepo,
            CryptoService crypto
    ) {
        this.tokenRepo = tokenRepo;
        this.userRepo = userRepo;
        this.profileRepo = profileRepo;
        this.backendRepo = backendRepo;
        this.sessionRepo = sessionRepo;
        this.auditRepo = auditRepo;
        this.crypto = crypto;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @PostMapping("/mcp")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> handleMcp(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Mcp-Session-Id", required = false) String sessionId,
            @RequestBody Map<String, Object> payload
    ) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing Bearer MCP API key");
        }
        String raw = authorization.substring(7).trim();
        McpTokenDocument tok = tokenRepo.findByTokenHash(crypto.sha256Hex(raw))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid MCP API key"));
        if (tok.getRevokedAt() != null || (tok.getExpiresAt() != null && tok.getExpiresAt().isBefore(Instant.now()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Revoked or expired MCP API key");
        }
        UserDocument user = userRepo.findById(tok.getUserId())
                .filter(UserDocument::isActive)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Token owner inactive"));

        tok.setLastUsedAt(Instant.now());
        tokenRepo.save(tok);

        String workspaceId = tok.getWorkspaceId();
        Object rpcId = payload.get("id");
        String method = String.valueOf(payload.getOrDefault("method", ""));
        Map<String, Object> params = payload.get("params") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();

        if ("initialize".equals(method)) {
            String sid = (sessionId != null && !sessionId.isBlank()) ? sessionId : UUID.randomUUID().toString();
            McpSessionDocument sess = sessionRepo.findById(sid).orElseGet(() -> {
                McpSessionDocument s = new McpSessionDocument();
                s.setSessionId(sid);
                s.setUserId(user.getId());
                s.setWorkspaceId(workspaceId);
                return s;
            });
            sess.setLastSeenAt(Instant.now());
            sessionRepo.save(sess);

            return ResponseEntity.ok()
                    .header("Mcp-Session-Id", sid)
                    .body(Map.of(
                            "jsonrpc", "2.0",
                            "id", rpcId != null ? rpcId : "",
                            "result", Map.of(
                                    "protocolVersion", "2025-03-26",
                                    "capabilities", Map.of("tools", Map.of("listChanged", true)),
                                    "serverInfo", Map.of("name", "mcp-hub-router", "version", "0.2.0")
                            )
                    ));
        }

        if (sessionId != null && !sessionId.isBlank()) {
            sessionRepo.findById(sessionId).ifPresent(s -> {
                s.setLastSeenAt(Instant.now());
                sessionRepo.save(s);
            });
        }

        Set<String> allowedTools = new HashSet<>(
                profileRepo.findById(tok.getProfileName())
                        .map(ToolProfileDocument::getAllowedTools)
                        .orElse(List.of())
        );

        if ("tools/list".equals(method)) {
            List<Map<String, Object>> aggregated = new ArrayList<>();
            for (McpBackendDocument b : backendRepo.findByEnabledTrue()) {
                try {
                    var spec = restClient.post().uri(b.getUrl())
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("X-Tenant-Id", workspaceId);
                    String bTok = crypto.decrypt(b.getAuthTokenEnc());
                    if (bTok != null && !bTok.isBlank()) spec = spec.header("Authorization", "Bearer " + bTok);
                    Map<String, Object> resp = spec
                            .body(Map.of("jsonrpc", "2.0", "id", "list", "method", "tools/list", "params", Map.of()))
                            .retrieve().body(Map.class);
                    if (resp != null && resp.get("result") instanceof Map<?, ?> res && res.get("tools") instanceof List<?> tools) {
                        Set<String> exposed = new HashSet<>(b.getExposedTools());
                        for (Object t : tools) {
                            if (t instanceof Map<?, ?> tm) {
                                String tName = String.valueOf(tm.get("name"));
                                if (allowedTools.contains(tName) && (exposed.isEmpty() || exposed.contains(tName))) {
                                    aggregated.add((Map<String, Object>) tm);
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
            return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", rpcId != null ? rpcId : "", "result", Map.of("tools", aggregated)));
        }

        if ("tools/call".equals(method)) {
            long start = System.currentTimeMillis();
            String toolName = String.valueOf(params.getOrDefault("name", ""));
            Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> a
                    ? (Map<String, Object>) a : Map.of();

            if (!allowedTools.contains(toolName)) {
                writeAudit(sessionId, user, workspaceId, null, toolName, args, System.currentTimeMillis() - start, 0, "denied", "Not in profile");
                return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", rpcId != null ? rpcId : "",
                        "error", Map.of("code", -32601, "message", "Tool not permitted: " + toolName)));
            }

            McpBackendDocument target = backendRepo.findByEnabledTrue().stream()
                    .filter(b -> b.getExposedTools().contains(toolName))
                    .findFirst().orElse(null);
            if (target == null) {
                return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", rpcId != null ? rpcId : "",
                        "error", Map.of("code", -32601, "message", "No enabled backend serves: " + toolName)));
            }

            try {
                var spec = restClient.post().uri(target.getUrl())
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Tenant-Id", workspaceId)
                        .header("X-User-Id", user.getId())
                        .header("X-Session-Id", sessionId != null ? sessionId : "");
                String bTok = crypto.decrypt(target.getAuthTokenEnc());
                if (bTok != null && !bTok.isBlank()) spec = spec.header("Authorization", "Bearer " + bTok);

                Map<String, Object> resp = spec.body(payload).retrieve().body(Map.class);
                String text = resp != null ? String.valueOf(resp.getOrDefault("result", "")) : "";
                writeAudit(sessionId, user, workspaceId, target.getName(), toolName, args, System.currentTimeMillis() - start, text.length(), "ok", null);
                return ResponseEntity.ok(resp != null ? resp : Map.of());
            } catch (Exception e) {
                writeAudit(sessionId, user, workspaceId, target.getName(), toolName, args, System.currentTimeMillis() - start, 0, "error", e.getMessage());
                return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", rpcId != null ? rpcId : "",
                        "error", Map.of("code", -32000, "message", "Backend error: " + e.getMessage())));
            }
        }

        return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", rpcId != null ? rpcId : "", "result", Map.of()));
    }

    private void writeAudit(String sid, UserDocument user, String ws, String backend, String tool,
                            Map<String, Object> args, long ms, int chars, String status, String err) {
        AuditLogDocument log = new AuditLogDocument();
        log.setSessionId(sid);
        log.setUserId(user.getId());
        log.setUsername(user.getUsername());
        log.setWorkspaceId(ws);
        log.setBackendName(backend);
        log.setToolName(tool);
        log.setArguments(args);
        log.setDurationMs(ms);
        log.setResponseChars(chars);
        log.setStatus(status);
        log.setErrorMessage(err);
        auditRepo.save(log);
    }
}
