package com.mcphub.worker.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcphub.worker.model.UserDoc;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.ScanResult;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class CodeGraphService {
    private static final Set<String> CODE_EXTS = Set.of(".java", ".kt", ".ts", ".tsx", ".js", ".py", ".sql", ".yml", ".yaml");
    private static final Pattern JAVA_IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([a-zA-Z0-9_.*]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern TS_IMPORT = Pattern.compile("import\\s+.*?\\s+from\\s+['\"]([^'\"]+)['\"]");

    private final CryptoHelper crypto;
    private final ObjectMapper mapper = new ObjectMapper();

    public CodeGraphService(CryptoHelper crypto) {
        this.crypto = crypto;
    }

    public boolean syncRepoIfChanged(Path repoDir, UserDoc.GitRepoEntry repo, UserDoc.GitConnection conn) throws Exception {
        String secret = conn != null ? crypto.decrypt(conn.getSecretEnc()) : null;
        String gitUser = conn != null && conn.getUsername() != null && !conn.getUsername().isBlank()
                ? conn.getUsername() : "x-access-token";
        var creds = new UsernamePasswordCredentialsProvider(gitUser, secret != null ? secret : "");
        String branch = repo.getIndexedBranch() != null && !repo.getIndexedBranch().isBlank() ? repo.getIndexedBranch() : "main";

        Collection<Ref> refs = Git.lsRemoteRepository()
                .setRemote(repo.getCloneUrl())
                .setHeads(true)
                .setCredentialsProvider(creds)
                .call();

        String remoteSha = refs.stream()
                .filter(r -> r.getName().equals("refs/heads/" + branch))
                .map(r -> r.getObjectId().getName())
                .findFirst().orElse(null);

        if (remoteSha != null && remoteSha.equals(repo.getLastIndexedCommit()) && Files.exists(repoDir.resolve(".git"))) {
            return false; // No new commits
        }

        if (Files.exists(repoDir.resolve(".git"))) {
            try (Git git = Git.open(repoDir.toFile())) {
                git.fetch().setCredentialsProvider(creds).call();
                git.checkout().setName(branch).call();
                git.pull().setCredentialsProvider(creds).call();
            }
        } else {
            Files.createDirectories(repoDir.getParent());
            try (Git ignored = Git.cloneRepository()
                    .setURI(repo.getCloneUrl())
                    .setDirectory(repoDir.toFile())
                    .setBranch(branch)
                    .setDepth(1)
                    .setCredentialsProvider(creds)
                    .call()) {
                // cloned
            }
        }
        repo.setLastIndexedCommit(remoteSha);
        repo.setLastIndexedAt(Instant.now());
        return true;
    }

    public Map<String, Integer> rebuildGraphAndLibs(Path tenantsRoot, String workspaceId) throws Exception {
        Path base = tenantsRoot.resolve(workspaceId);
        Path reposRoot = base.resolve("repos");
        Path jarsRoot = base.resolve("jars");
        Path codeDir = base.resolve("code");
        Path mdDir = base.resolve("docs").resolve("extracted_md");
        Files.createDirectories(codeDir);

        // 1. Extract JAR APIs directly in JVM using ClassGraph
        Map<String, Object> libSymbols = new LinkedHashMap<>();
        if (Files.exists(jarsRoot)) {
            try (Stream<Path> walk = Files.walk(jarsRoot)) {
                for (Path jar : walk.filter(p -> p.toString().endsWith(".jar")
                        && !p.toString().endsWith("-sources.jar")
                        && !p.toString().endsWith("-javadoc.jar")).toList()) {
                    try (ScanResult scan = new ClassGraph().overrideClasspath(jar.toString()).enableClassInfo().enableMethodInfo().enableFieldInfo().scan()) {
                        for (ClassInfo ci : scan.getAllClasses()) {
                            if (ci.isAnonymousInnerClass() || !ci.isPublic()) continue;
                            List<String> methods = ci.getDeclaredMethodInfo().stream()
                                    .filter(m -> m.isPublic())
                                    .map(m -> m.getTypeSignatureOrTypeDescriptorStr() + " " + m.getName() + m.getParameterInfo().length)
                                    .limit(40).toList();
                            libSymbols.put(ci.getName(), Map.of(
                                    "artifact", jar.getFileName().toString(),
                                    "kind", ci.isInterface() ? "interface" : "class",
                                    "methods", methods
                            ));
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        mapper.writerWithDefaultPrettyPrinter().writeValue(codeDir.resolve("libs_index.json").toFile(), Map.of("symbols", libSymbols));

        // 2. Scan repos -> graph nodes + IMPORTS / USES_LIB_SYMBOL edges
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> links = new ArrayList<>();
        Map<String, String> simpleNameToNode = new HashMap<>();

        if (Files.exists(reposRoot)) {
            try (Stream<Path> repos = Files.list(reposRoot)) {
                for (Path repoDir : repos.filter(Files::isDirectory).toList()) {
                    String repoName = repoDir.getFileName().toString();
                    try (Stream<Path> files = Files.walk(repoDir)) {
                        for (Path f : files.filter(Files::isRegularFile).toList()) {
                            String s = f.toString();
                            if (s.contains("/.git/") || s.contains("/target/") || s.contains("/build/") || s.contains("/node_modules/")) continue;
                            String fname = f.getFileName().toString();
                            String ext = fname.contains(".") ? fname.substring(fname.lastIndexOf('.')).toLowerCase() : "";
                            if (!CODE_EXTS.contains(ext)) continue;

                            String rel = repoName + "/" + repoDir.relativize(f);
                            nodes.add(Map.of("id", rel, "label", fname, "kind", ext.substring(1), "repo", repoName));
                            simpleNameToNode.put(fname.substring(0, fname.lastIndexOf('.')), rel);

                            String text = Files.readString(f, StandardCharsets.UTF_8);
                            if (ext.equals(".java") || ext.equals(".kt")) {
                                Matcher m = JAVA_IMPORT.matcher(text);
                                while (m.find()) {
                                    String imp = m.group(1);
                                    String type = libSymbols.containsKey(imp) ? "USES_LIB_SYMBOL" : "IMPORTS";
                                    links.add(Map.of("source", rel, "target", imp, "type", type));
                                }
                            } else if (ext.equals(".ts") || ext.equals(".tsx") || ext.equals(".js")) {
                                Matcher m = TS_IMPORT.matcher(text);
                                while (m.find()) {
                                    links.add(Map.of("source", rel, "target", m.group(1), "type", "IMPORTS"));
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Link extracted Markdown docs -> Code nodes (DOCUMENTED_IN)
        if (Files.exists(mdDir)) {
            try (Stream<Path> mds = Files.walk(mdDir)) {
                for (Path mdFile : mds.filter(Files::isRegularFile).toList()) {
                    String mdText = Files.readString(mdFile, StandardCharsets.UTF_8);
                    String docNodeId = "doc:" + mdFile.getFileName();
                    for (var entry : simpleNameToNode.entrySet()) {
                        String sym = entry.getKey();
                        if (sym.length() >= 5 && mdText.contains(sym)) {
                            links.add(Map.of("source", entry.getValue(), "target", docNodeId, "type", "DOCUMENTED_IN"));
                        }
                    }
                }
            }
        }

        mapper.writeValue(codeDir.resolve("graph.json").toFile(), Map.of("nodes", nodes, "links", links));
        return Map.of("nodes", nodes.size(), "links", links.size(), "lib_symbols", libSymbols.size());
    }
}
