package com.mcphub.router.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Document("mcp_sessions")
public class McpSessionDocument {
    @Id
    private String sessionId;
    private String userId;
    private String workspaceId;
    private String activeProject;
    private List<String> seenKeys = new ArrayList<>();
    private Instant createdAt = Instant.now();

    @Indexed(expireAfter = "24h")
    private Instant lastSeenAt = Instant.now();

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(String workspaceId) { this.workspaceId = workspaceId; }
    public String getActiveProject() { return activeProject; }
    public void setActiveProject(String activeProject) { this.activeProject = activeProject; }
    public List<String> getSeenKeys() { return seenKeys; }
    public void setSeenKeys(List<String> seenKeys) { this.seenKeys = seenKeys; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
}
