package com.mcphub.worker.controller;

import com.mcphub.worker.config.WorkerProperties;
import com.mcphub.worker.model.SyncJobDoc;
import com.mcphub.worker.model.UserDoc;
import com.mcphub.worker.repo.SyncJobRepo;
import com.mcphub.worker.repo.UserDocRepo;
import com.mcphub.worker.service.CodeGraphService;
import com.mcphub.worker.service.DocsEtlService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

@RestController
public class SyncController {
    private final WorkerProperties props;
    private final UserDocRepo userRepo;
    private final SyncJobRepo jobRepo;
    private final CodeGraphService codeService;
    private final DocsEtlService docsService;

    public SyncController(
            WorkerProperties props,
            UserDocRepo userRepo,
            SyncJobRepo jobRepo,
            CodeGraphService codeService,
            DocsEtlService docsService
    ) {
        this.props = props;
        this.userRepo = userRepo;
        this.jobRepo = jobRepo;
        this.codeService = codeService;
        this.docsService = docsService;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @PostMapping("/jobs/sync-user/{username}")
    public Map<String, Object> syncUser(@PathVariable String username) {
        UserDoc user = userRepo.findByUsernameAndActiveTrue(username).orElse(null);
        if (user == null) return Map.of("error", "User not found: " + username);

        String ws = user.getWorkspaceId();
        Path tenantsRoot = Path.of(props.tenantsRoot());

        // 1. Sync enabled Git repos via JGit
        int reposUpdated = 0;
        for (UserDoc.GitRepoEntry repo : user.getSources().getGitRepos()) {
            if (!repo.isEnabled()) continue;
            var conn = user.getConnections().getGit().stream()
                    .filter(c -> c.getId().equals(repo.getConnectionId()))
                    .findFirst().orElse(null);
            try {
                Path repoDir = tenantsRoot.resolve(ws).resolve("repos").resolve(repo.getRepoName());
                if (codeService.syncRepoIfChanged(repoDir, repo, conn)) {
                    reposUpdated++;
                }
            } catch (Exception e) {
                SyncJobDoc errJob = new SyncJobDoc();
                errJob.setUserId(user.getId());
                errJob.setWorkspaceId(ws);
                errJob.setSourceType("git");
                errJob.setSourceRef(repo.getRepoName());
                errJob.setStatus("failed");
                errJob.setMessage(e.getMessage());
                errJob.setFinishedAt(Instant.now());
                jobRepo.save(errJob);
            }
        }
        userRepo.save(user);

        // 2. Sync docs (user docDirs + uploaded mcp-hub/<ws>/documents + techDocs)
        int docsUpdated = 0;
        for (String dir : user.getSources().getDocDirs()) {
            docsUpdated += docsService.indexDirectory(tenantsRoot, ws, Path.of(dir), "");
        }
        for (UserDoc.TechDocEntry td : user.getSources().getTechDocs()) {
            docsUpdated += docsService.indexDirectory(tenantsRoot, ws, Path.of(td.getPath()), td.getTag());
        }
        docsUpdated += docsService.indexDirectory(
                tenantsRoot, ws, Path.of(props.fileserverRoot(), "mcp-hub", ws), "");

        // 3. Rebuild graph + ClassGraph JAR index + MD->Graph links
        Map<String, Integer> codeStats = Map.of();
        try {
            codeStats = codeService.rebuildGraphAndLibs(tenantsRoot, ws);
        } catch (Exception ignored) {}

        SyncJobDoc job = new SyncJobDoc();
        job.setUserId(user.getId());
        job.setWorkspaceId(ws);
        job.setSourceType("all");
        job.setSourceRef(ws);
        job.setStatus("success");
        job.setMessage("reposUpdated=" + reposUpdated + ", docsUpdated=" + docsUpdated + ", code=" + codeStats);
        job.setFinishedAt(Instant.now());
        jobRepo.save(job);

        return Map.of("workspace_id", ws, "repos_updated", reposUpdated, "docs_updated", docsUpdated, "code", codeStats);
    }

    public record IndexDocReq(String filePath, String techTag) {}

    @PostMapping("/jobs/index-doc/{username}")
    public Map<String, Object> indexSingleDoc(@PathVariable String username, @RequestBody IndexDocReq req) {
        UserDoc user = userRepo.findByUsernameAndActiveTrue(username).orElse(null);
        if (user == null) return Map.of("updated", false);
        String ws = user.getWorkspaceId();
        boolean updated = docsService.indexFile(Path.of(props.tenantsRoot()), ws, Path.of(req.filePath()), req.techTag());
        if (updated) {
            try {
                codeService.rebuildGraphAndLibs(Path.of(props.tenantsRoot()), ws);
            } catch (Exception ignored) {}
        }
        return Map.of("workspace_id", ws, "updated", updated);
    }

    @Scheduled(fixedDelayString = "${mcp-hub.sync-interval-ms:900000}")
    public void scheduledSyncAll() {
        for (UserDoc u : userRepo.findByActiveTrue()) {
            syncUser(u.getUsername());
        }
    }
}
