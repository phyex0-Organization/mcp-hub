package com.mcphub.worker.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Document("users")
public class UserDoc {
    @Id
    private String id;
    private String username;
    private String workspaceId;
    private boolean active = true;
    private Connections connections = new Connections();
    private Sources sources = new Sources();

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
        private String provider;
        private String baseUrl;
        private String username;
        private String secretEnc;
        public String getId() { return id; }
        public String getProvider() { return provider; }
        public String getBaseUrl() { return baseUrl; }
        public String getUsername() { return username; }
        public String getSecretEnc() { return secretEnc; }
    }

    public static class RegistryConnection {
        private String id;
        private String provider;
        private String type;
        private String url;
        private String username;
        private String secretEnc;
        private List<String> includeGroups = new ArrayList<>();
        public String getId() { return id; }
        public String getProvider() { return provider; }
        public String getType() { return type; }
        public String getUrl() { return url; }
        public String getUsername() { return username; }
        public String getSecretEnc() { return secretEnc; }
        public List<String> getIncludeGroups() { return includeGroups; }
    }

    public static class Sources {
        private List<GitRepoEntry> gitRepos = new ArrayList<>();
        private List<String> docDirs = new ArrayList<>();
        private List<TechDocEntry> techDocs = new ArrayList<>();
        public List<GitRepoEntry> getGitRepos() { return gitRepos; }
        public List<String> getDocDirs() { return docDirs; }
        public List<TechDocEntry> getTechDocs() { return techDocs; }
    }

    public static class GitRepoEntry {
        private String connectionId;
        private String repoName;
        private String cloneUrl;
        private String indexedBranch = "main";
        private boolean enabled = true;
        private String lastIndexedCommit;
        private Instant lastIndexedAt;
        public String getConnectionId() { return connectionId; }
        public String getRepoName() { return repoName; }
        public String getCloneUrl() { return cloneUrl; }
        public String getIndexedBranch() { return indexedBranch; }
        public boolean isEnabled() { return enabled; }
        public String getLastIndexedCommit() { return lastIndexedCommit; }
        public void setLastIndexedCommit(String lastIndexedCommit) { this.lastIndexedCommit = lastIndexedCommit; }
        public Instant getLastIndexedAt() { return lastIndexedAt; }
        public void setLastIndexedAt(Instant lastIndexedAt) { this.lastIndexedAt = lastIndexedAt; }
    }

    public static class TechDocEntry {
        private String tag;
        private String path;
        public String getTag() { return tag; }
        public String getPath() { return path; }
    }

    public String getId() { return id; }
    public String getUsername() { return username; }
    public String getWorkspaceId() { return workspaceId != null && !workspaceId.isBlank() ? workspaceId : username; }
    public boolean isActive() { return active; }
    public Connections getConnections() { return connections; }
    public Sources getSources() { return sources; }
}
