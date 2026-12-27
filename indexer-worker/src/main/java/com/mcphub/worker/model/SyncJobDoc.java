package com.mcphub.worker.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document("sync_jobs")
public class SyncJobDoc {
    @Id
    private String id;
    private String userId;
    private String workspaceId;
    private String sourceType;
    private String sourceRef;
    private String status;
    private String message;
    private Instant startedAt = Instant.now();
    private Instant finishedAt;

    public String getId() { return id; }
    public void setUserId(String userId) { this.userId = userId; }
    public void setWorkspaceId(String workspaceId) { this.workspaceId = workspaceId; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public void setSourceRef(String sourceRef) { this.sourceRef = sourceRef; }
    public void setStatus(String status) { this.status = status; }
    public void setMessage(String message) { this.message = message; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }
}
