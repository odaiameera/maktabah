package org.booklore.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app")
@Getter
@Setter
public class AppProperties {
    private String pathConfig;
    private String bookdropFolder;
    private String version;
    private RemoteAuth remoteAuth;
    private Boolean forceDisableOidc = false;

    /**
     * Type of disk storage where library files are stored.
     * Defaults to LOCAL. Set to NETWORK if using NFS, SMB/CIFS, or other network-mounted storage.
     * Some features like file move/reorganization are disabled on network storage due to
     * unreliable atomic operations that can cause data corruption or loss.
     */
    private String diskType = "LOCAL";
    private Search search = new Search();

    public boolean isLocalStorage() {
        return "LOCAL".equalsIgnoreCase(diskType);
    }

    @Getter
    @Setter
    public static class Search {
        private boolean enabled = true;
        private boolean workerEnabled = true;
        private String meilisearchUrl = "http://meilisearch:7700";
        private String meilisearchApiKey = "";
        private String ollamaUrl = "http://host.docker.internal:11434";
        private String ollamaModel = "nomic-embed-text-v2-moe";
        private String ollamaChatModel = "";
        private String ollamaKeepAlive = "15m";
        private int ollamaBatchSize = 24;
        private int vectorDimensions = 256;
        private boolean hybridEnabled = true;
        private double semanticRatio = 0.45;
        private int chunkMaxTokens = 360;
        private int chunkOverlapTokens = 40;
        private int pipelineVersion = 1;
    }

    @Getter
    @Setter
    public static class RemoteAuth {
        private boolean enabled;
        private boolean createNewUsers;
        private String headerName;
        private String headerUser;
        private String headerEmail;
        private String headerGroups;
        private String adminGroup;
        private String groupsDelimiter = "\\s+";  // Default to whitespace for backward compatibility
    }
}
