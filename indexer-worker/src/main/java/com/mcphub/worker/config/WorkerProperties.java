package com.mcphub.worker.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "mcp-hub")
public record WorkerProperties(
        String tenantsRoot,
        String fileserverRoot,
        String masterEncryptionKey,
        long syncIntervalMs
) {}
