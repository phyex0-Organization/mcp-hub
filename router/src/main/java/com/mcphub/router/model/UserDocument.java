package com.mcphub.router.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Document("users")
public class UserDocument {
    @Id
    private String id;

    @Indexed(unique = true)
    private String username;
    private String passwordHash;
    private String role = "user"; // "admin" | "user"
    private String workspaceId;
    private boolean active = true;

    private Connections connections = new Connections();
    private Sources sources = new Sources();
    private LlmEnv llmEnv = new LlmEnv();

    private Instant createdAt = Instant.now();
    private Instant updatedAt = Instant.now();

    public static class Connections {
        private List<GitConnection> git = new ArrayList<>();
        private List<RegistryConnection> registries = new ArrayList<>();

        public List<GitConnection> getGit() { return git; }
        public void setGit(List<GitConnection> git) { this.git = git; }
        public List<RegistryConnection> getRegistries() { return registries; }
        public void setRegistries(List<RegistryConnection> registries) { this.registries = registries; }
    }

    public static class GitConnection {
        private String id;
        private String provider; // bitbucket | github | gitlab
        private String baseUrl;
        private String username;
        private String secretEnc;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getSecretEnc() { return secretEnc; }
        public void setSecretEnc(String secretEnc) { this.secretEnc = secretEnc; }
    }

    public static class RegistryConnection {
        private String id;
        private String provider; // nexus | jfrog
        private String type;     // maven | npm
        private String url;
        private String username;
        private String secretEnc;
        private List<String> includeGroups = new ArrayList<>();

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getSecretEnc() { return secretEnc; }
        public void setSecretEnc(String secretEnc) { this.secretEnc = secretEnc; }
        public List<String> getIncludeGroups() { return includeGroups; }
        public void setIncludeGroups(List<String> includeGroups) { this.includeGroups = includeGroups; }
    }

    public static class Sources {
        private List<GitRepoEntry> gitRepos = new ArrayList<>();
        private List<String> docDirs = new ArrayList<>();
        private List<TechDocEntry> techDocs = new ArrayList<>();

        public List<GitRepoEntry> getGitRepos() { return gitRepos; }
        public void setGitRepos(List<GitRepoEntry> gitRepos) { this.gitRepos = gitRepos; }
        public List<String> getDocDirs() { return docDirs; }
        public void setDocDirs(List<String> docDirs) { this.docDirs = docDirs; }
        public List<TechDocEntry> getTechDocs() { return techDocs; }
        public void setTechDocs(List<TechDocEntry> techDocs) { this.techDocs = techDocs; }
    }

    public static class GitRepoEntry {
        private String connectionId;
        private String repoName;
        private String cloneUrl;
        private List<String> availableBranches = new ArrayList<>();
        private String indexedBranch = "main";
        private boolean enabled = true;
        private String lastIndexedCommit;
        private Instant lastIndexedAt;

        public String getConnectionId() { return connectionId; }
        public void setConnectionId(String connectionId) { this.connectionId = connectionId; }
        public String getRepoName() { return repoName; }
        public void setRepoName(String repoName) { this.repoName = repoName; }
        public String getCloneUrl() { return cloneUrl; }
        public void setCloneUrl(String cloneUrl) { this.cloneUrl = cloneUrl; }
        public List<String> getAvailableBranches() { return availableBranches; }
        public void setAvailableBranches(List<String> availableBranches) { this.availableBranches = availableBranches; }
        public String getIndexedBranch() { return indexedBranch; }
        public void setIndexedBranch(String indexedBranch) { this.indexedBranch = indexedBranch; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getLastIndexedCommit() { return lastIndexedCommit; }
        public void setLastIndexedCommit(String lastIndexedCommit) { this.lastIndexedCommit = lastIndexedCommit; }
        public Instant getLastIndexedAt() { return lastIndexedAt; }
        public void setLastIndexedAt(Instant lastIndexedAt) { this.lastIndexedAt = lastIndexedAt; }
    }

    public static class TechDocEntry {
        private String tag;
        private String path;

        public String getTag() { return tag; }
        public void setTag(String tag) { this.tag = tag; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
    }

    public static class LlmEnv {
        private String provider = "openai-compatible";
        private String baseUrl;
        private String model;
        private String apiKeyEnc;
        private Map<String, String> extraEnv = new HashMap<>();

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiKeyEnc() { return apiKeyEnc; }
        public void setApiKeyEnc(String apiKeyEnc) { this.apiKeyEnc = apiKeyEnc; }
        public Map<String, String> getExtraEnv() { return extraEnv; }
        public void setExtraEnv(Map<String, String> extraEnv) { this.extraEnv = extraEnv; }
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(String workspaceId) { this.workspaceId = workspaceId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public Connections getConnections() { return connections; }
    public void setConnections(Connections connections) { this.connections = connections; }
    public Sources getSources() { return sources; }
    public void setSources(Sources sources) { this.sources = sources; }
    public LlmEnv getLlmEnv() { return llmEnv; }
    public void setLlmEnv(LlmEnv llmEnv) { this.llmEnv = llmEnv; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
