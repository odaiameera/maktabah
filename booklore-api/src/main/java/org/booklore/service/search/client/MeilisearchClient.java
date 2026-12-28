package org.booklore.service.search.client;

import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Direct Java 25 HTTP client for Meilisearch v1.13+ avoiding external SDK Jackson 2 conflicts.
 */
@Slf4j
@Component
public class MeilisearchClient {

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public MeilisearchClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isHealthy() {
        try {
            HttpResponse<String> resp = send("GET", "/health", null, Duration.ofSeconds(3));
            if (resp.statusCode() != 200) {
                return false;
            }
            JsonNode node = objectMapper.readTree(resp.body());
            return "available".equalsIgnoreCase(node.path("status").asText());
        } catch (Exception e) {
            return false;
        }
    }

    public long ensureIndex(String uid, String primaryKey) throws IOException, InterruptedException {
        HttpResponse<String> check = send("GET", "/indexes/" + encode(uid), null, Duration.ofSeconds(5));
        if (check.statusCode() == 200) {
            return -1L;
        }
        Map<String, Object> payload = Map.of("uid", uid, "primaryKey", primaryKey);
        HttpResponse<String> create = send("POST", "/indexes", payload, Duration.ofSeconds(10));
        if (create.statusCode() >= 200 && create.statusCode() < 300) {
            return extractTaskUid(create.body());
        }
        throw new IOException("Failed to create Meilisearch index '" + uid + "': HTTP " + create.statusCode() + " " + create.body());
    }

    public long updateSettings(String uid, Map<String, Object> settings) throws IOException, InterruptedException {
        HttpResponse<String> resp = send("PATCH", "/indexes/" + encode(uid) + "/settings", settings, Duration.ofSeconds(15));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return extractTaskUid(resp.body());
        }
        throw new IOException("Failed updating settings for '" + uid + "': HTTP " + resp.statusCode() + " " + resp.body());
    }

    /**
     * Full document upsert ({@code POST /indexes/{uid}/documents}).
     */
    public long replaceDocuments(String uid, List<Map<String, Object>> documents) throws IOException, InterruptedException {
        if (documents == null || documents.isEmpty()) {
            return -1L;
        }
        HttpResponse<String> resp = send("POST", "/indexes/" + encode(uid) + "/documents?primaryKey=id",
                documents, Duration.ofSeconds(30));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return extractTaskUid(resp.body());
        }
        throw new IOException("Failed indexing documents into '" + uid + "': HTTP " + resp.statusCode() + " " + resp.body());
    }

    /**
     * Partial document merge ({@code PUT /indexes/{uid}/documents}) — used by the async vector worker
     * to attach {@code _vectors} without re-extracting or overwriting lexical fields.
     */
    public long patchDocuments(String uid, List<Map<String, Object>> partialDocuments) throws IOException, InterruptedException {
        if (partialDocuments == null || partialDocuments.isEmpty()) {
            return -1L;
        }
        HttpResponse<String> resp = send("PUT", "/indexes/" + encode(uid) + "/documents?primaryKey=id",
                partialDocuments, Duration.ofSeconds(30));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return extractTaskUid(resp.body());
        }
        throw new IOException("Failed patching documents in '" + uid + "': HTTP " + resp.statusCode() + " " + resp.body());
    }

    public JsonNode fetchDocuments(String uid, String filter, List<String> fields, int limit, int offset)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (filter != null && !filter.isBlank()) {
            body.put("filter", filter);
        }
        if (fields != null && !fields.isEmpty()) {
            body.put("fields", fields);
        }
        body.put("limit", limit);
        body.put("offset", offset);

        HttpResponse<String> resp = send("POST", "/indexes/" + encode(uid) + "/documents/fetch",
                body, Duration.ofSeconds(15));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return objectMapper.readTree(resp.body()).path("results");
        }
        throw new IOException("Failed fetching documents from '" + uid + "': HTTP " + resp.statusCode() + " " + resp.body());
    }

    public long deleteDocument(String uid, String docId) throws IOException, InterruptedException {
        HttpResponse<String> resp = send("DELETE", "/indexes/" + encode(uid) + "/documents/" + encode(docId),
                null, Duration.ofSeconds(10));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300 || resp.statusCode() == 404) {
            return resp.statusCode() == 404 ? -1L : extractTaskUid(resp.body());
        }
        throw new IOException("Failed deleting document '" + docId + "' from '" + uid + "': HTTP " + resp.statusCode());
    }

    public long deleteDocumentsByFilter(String uid, String filter) throws IOException, InterruptedException {
        HttpResponse<String> resp = send("POST", "/indexes/" + encode(uid) + "/documents/delete",
                Map.of("filter", filter), Duration.ofSeconds(15));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return extractTaskUid(resp.body());
        }
        throw new IOException("Failed deleting documents by filter from '" + uid + "': HTTP " + resp.statusCode() + " " + resp.body());
    }

    public JsonNode multiSearch(List<Map<String, Object>> queries) throws IOException, InterruptedException {
        HttpResponse<String> resp = send("POST", "/multi-search", Map.of("queries", queries), Duration.ofSeconds(10));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return objectMapper.readTree(resp.body());
        }
        throw new IOException("Meilisearch /multi-search failed with HTTP " + resp.statusCode() + ": " + resp.body());
    }

    public JsonNode searchIndex(String uid, Map<String, Object> query) throws IOException, InterruptedException {
        HttpResponse<String> resp = send("POST", "/indexes/" + encode(uid) + "/search", query, Duration.ofSeconds(10));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return objectMapper.readTree(resp.body());
        }
        throw new IOException("Meilisearch search on '" + uid + "' failed with HTTP " + resp.statusCode() + ": " + resp.body());
    }

    public JsonNode getIndexStats(String uid) {
        try {
            HttpResponse<String> resp = send("GET", "/indexes/" + encode(uid) + "/stats", null, Duration.ofSeconds(5));
            if (resp.statusCode() == 200) {
                return objectMapper.readTree(resp.body());
            }
        } catch (Exception e) {
            log.debug("Failed fetching stats for index '{}': {}", uid, e.getMessage());
        }
        return null;
    }

    public void waitForTask(long taskUid, Duration timeout) throws IOException, InterruptedException {
        if (taskUid < 0) {
            return;
        }
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> resp = send("GET", "/tasks/" + taskUid, null, Duration.ofSeconds(5));
            if (resp.statusCode() == 200) {
                JsonNode task = objectMapper.readTree(resp.body());
                String status = task.path("status").asText();
                if ("succeeded".equalsIgnoreCase(status)) {
                    return;
                }
                if ("failed".equalsIgnoreCase(status) || "canceled".equalsIgnoreCase(status)) {
                    throw new IOException("Meilisearch task " + taskUid + " " + status + ": " + task.path("error"));
                }
            }
            Thread.sleep(150);
        }
        throw new IOException("Timed out waiting for Meilisearch task " + taskUid);
    }

    private HttpResponse<String> send(String method, String path, Object bodyObj, Duration timeout)
            throws IOException, InterruptedException {
        AppProperties.Search cfg = appProperties.getSearch();
        String baseUrl = trimTrailingSlash(cfg.getMeilisearchUrl());
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout);

        String apiKey = cfg.getMeilisearchApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }

        if (bodyObj != null) {
            String json = objectMapper.writeValueAsString(bodyObj);
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private long extractTaskUid(String responseBody) {
        try {
            JsonNode node = objectMapper.readTree(responseBody);
            return node.path("taskUid").asLong(-1L);
        } catch (Exception e) {
            return -1L;
        }
    }

    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8);
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) {
            return "http://localhost:7700";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
