package com.mcphub.router.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Document("mcp_backends")
public class McpBackendDocument {
    @Id
    private String name;
    private String url;
    private String source = "ui"; // compose | ui
    private boolean enabled = true;
    private List<String> exposedTools = new ArrayList<>();
    private String authTokenEnc;
    private Instant updatedAt = Instant.now();

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public List<String> getExposedTools() { return exposedTools; }
    public void setExposedTools(List<String> exposedTools) { this.exposedTools = exposedTools; }
    public String getAuthTokenEnc() { return authTokenEnc; }
    public void setAuthTokenEnc(String authTokenEnc) { this.authTokenEnc = authTokenEnc; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
