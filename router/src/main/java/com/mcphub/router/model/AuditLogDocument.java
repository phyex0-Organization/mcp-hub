package com.mcphub.router.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.Map;

@Document("audit_logs")
@CompoundIndex(name = "idx_workspace_time", def = "{'workspaceId': 1, 'createdAt': -1}")
@CompoundIndex(name = "idx_session_time", def = "{'sessionId': 1, 'createdAt': 1}")
public class AuditLogDocument {
    @Id
    private String id;
    private String sessionId;
    private String userId;
    private String username;
    private String workspaceId;
    private String backendName;
    private String toolName;
    private Map<String, Object> arguments;
    private long durationMs;
    private int responseChars;
    private String status; // ok | error | denied
    private String errorMessage;
    private Instant createdAt = Instant.now();

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(String workspaceId) { this.workspaceId = workspaceId; }
    public String getBackendName() { return backendName; }
    public void setBackendName(String backendName) { this.backendName = backendName; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public Map<String, Object> getArguments() { return arguments; }
    public void setArguments(Map<String, Object> arguments) { this.arguments = arguments; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public int getResponseChars() { return responseChars; }
    public void setResponseChars(int responseChars) { this.responseChars = responseChars; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
