package com.mcphub.router.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "mcp-hub")
public record HubProperties(
        String bootstrapConfig,
        String bootstrapAdminUser,
        String bootstrapAdminPassword,
        String masterEncryptionKey,
        String jwtSecret,
        int jwtExpireHours,
        String mcpPublicUrl,
        String fileserverRoot,
        String indexerWorkerUrl
) {}
