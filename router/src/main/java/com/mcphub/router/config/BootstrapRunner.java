package com.mcphub.router.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.mcphub.router.model.McpBackendDocument;
import com.mcphub.router.model.ToolProfileDocument;
import com.mcphub.router.model.UserDocument;
import com.mcphub.router.repo.McpBackendRepository;
import com.mcphub.router.repo.ToolProfileRepository;
import com.mcphub.router.repo.UserRepository;
import com.mcphub.router.service.CryptoService;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
public class BootstrapRunner implements CommandLineRunner {
    private final HubProperties props;
    private final UserRepository userRepo;
    private final McpBackendRepository backendRepo;
    private final ToolProfileRepository profileRepo;
    private final CryptoService crypto;

    public BootstrapRunner(
            HubProperties props,
            UserRepository userRepo,
            McpBackendRepository backendRepo,
            ToolProfileRepository profileRepo,
            CryptoService crypto
    ) {
        this.props = props;
        this.userRepo = userRepo;
        this.backendRepo = backendRepo;
        this.profileRepo = profileRepo;
        this.crypto = crypto;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void run(String... args) throws Exception {
        if (!userRepo.existsByUsername(props.bootstrapAdminUser())) {
            UserDocument admin = new UserDocument();
            admin.setUsername(props.bootstrapAdminUser());
            admin.setPasswordHash(crypto.hashPassword(props.bootstrapAdminPassword()));
            admin.setRole("admin");
            admin.setWorkspaceId(props.bootstrapAdminUser());
            userRepo.save(admin);
        }

        // Default profile fallback
        if (!profileRepo.existsById("backend-dev")) {
            ToolProfileDocument def = new ToolProfileDocument();
            def.setName("backend-dev");
            def.setDescription("Default coding & docs profile");
            def.setAllowedTools(List.of(
                    "search_symbol", "get_symbol_api", "query_code_graph", "find_usages",
                    "search_docs", "get_doc_section", "search_tech_docs"
            ));
            profileRepo.save(def);
        }

        Path cfg = Path.of(props.bootstrapConfig());
        if (!Files.exists(cfg)) return;

        ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
        Map<String, Object> data = yaml.readValue(cfg.toFile(), Map.class);
        if (data == null) return;

        Object backendsObj = data.get("backends");
        if (backendsObj instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    String name = String.valueOf(m.get("name"));
                    if (!backendRepo.existsById(name)) {
                        McpBackendDocument b = new McpBackendDocument();
                        b.setName(name);
                        b.setUrl(String.valueOf(m.get("url")));
                        b.setSource("compose");
                        b.setEnabled(!Boolean.FALSE.equals(m.get("enabled")));
                        if (m.get("exposed_tools") instanceof List<?> tools) {
                            b.setExposedTools(tools.stream().map(String::valueOf).toList());
                        }
                        backendRepo.save(b);
                    }
                }
            }
        }
    }
}
