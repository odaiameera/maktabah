package org.booklore.service.search.client;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight Java 25 HTTP client for Ollama's {@code /api/embed} endpoint tailored for
 * {@code nomic-embed-text-v2-moe}:
 * <ul>
 *   <li>Enforces mandatory asymmetric prefixes ({@code "search_document: "} vs {@code "search_query: "}).</li>
 *   <li>Slices Matryoshka representations (e.g. {@code 768 -> 256} dims) and L2-normalizes float32 vectors.</li>
 *   <li>Caches warm query vectors in Caffeine to keep repeated/paginated searches instantaneous.</li>
 * </ul>
 */
@Slf4j
@Component
public class OllamaEmbeddingClient {

    public static final String DOCUMENT_PREFIX = "search_document: ";
    public static final String QUERY_PREFIX = "search_query: ";

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Cache<String, float[]> queryVectorCache;

    public OllamaEmbeddingClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.queryVectorCache = Caffeine.newBuilder()
                .maximumSize(512)
                .expireAfterWrite(Duration.ofMinutes(30))
                .build();
    }

    public record OllamaHealth(boolean reachable, boolean modelInstalled, String configuredModel, String message) {
    }

    public OllamaHealth checkHealth() {
        AppProperties.Search cfg = appProperties.getSearch();
        String baseUrl = trimTrailingSlash(cfg.getOllamaUrl());
        String model = cfg.getOllamaModel();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/tags"))
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return new OllamaHealth(false, false, model, "HTTP " + resp.statusCode() + " from Ollama /api/tags");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode models = root.path("models");
            boolean found = false;
            if (models.isArray()) {
                String expectedBase = model.contains(":") ? model : model + ":";
                for (JsonNode m : models) {
                    String name = m.path("name").asText("");
                    if (name.equalsIgnoreCase(model) || name.toLowerCase().startsWith(expectedBase.toLowerCase())) {
                        found = true;
                        break;
                    }
                }
            }
            String msg = found
                    ? "Ollama healthy and model '" + model + "' is installed"
                    : "Ollama reachable, but model '" + model + "' is not pulled yet (run: ollama pull " + model + ")";
            return new OllamaHealth(true, found, model, msg);
        } catch (Exception e) {
            return new OllamaHealth(false, false, model, "Ollama unreachable at " + baseUrl + ": " + e.getMessage());
        }
    }

    public List<float[]> embedDocuments(List<String> rawDocuments) throws IOException, InterruptedException {
        if (rawDocuments == null || rawDocuments.isEmpty()) {
            return List.of();
        }
        List<String> prefixed = new ArrayList<>(rawDocuments.size());
        for (String doc : rawDocuments) {
            String text = doc == null ? "" : doc.trim();
            prefixed.add(text.startsWith(DOCUMENT_PREFIX) ? text : DOCUMENT_PREFIX + text);
        }
        return callEmbedApi(prefixed, Duration.ofSeconds(90));
    }

    public float[] embedQuery(String rawQuery) throws IOException, InterruptedException {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        AppProperties.Search cfg = appProperties.getSearch();
        String trimmed = rawQuery.trim();
        String cacheKey = cfg.getOllamaModel() + ":" + cfg.getVectorDimensions() + ":" + trimmed;
        float[] cached = queryVectorCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        String prefixed = trimmed.startsWith(QUERY_PREFIX) ? trimmed : QUERY_PREFIX + trimmed;
        List<float[]> vectors = callEmbedApi(List.of(prefixed), Duration.ofSeconds(8));
        if (vectors.isEmpty()) {
            return null;
        }
        float[] vec = vectors.getFirst();
        queryVectorCache.put(cacheKey, vec);
        return vec;
    }

    private List<float[]> callEmbedApi(List<String> inputs, Duration timeout) throws IOException, InterruptedException {
        AppProperties.Search cfg = appProperties.getSearch();
        String baseUrl = trimTrailingSlash(cfg.getOllamaUrl());
        int targetDims = Math.max(64, cfg.getVectorDimensions());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getOllamaModel());
        body.put("input", inputs);
        body.put("truncate", true);
        if (cfg.getOllamaKeepAlive() != null && !cfg.getOllamaKeepAlive().isBlank()) {
            body.put("keep_alive", cfg.getOllamaKeepAlive());
        }

        String jsonPayload = objectMapper.writeValueAsString(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/embed"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Ollama /api/embed failed with HTTP " + response.statusCode() + ": " + response.body());
        }

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode embeddingsNode = root.path("embeddings");
        if (!embeddingsNode.isArray() || embeddingsNode.size() != inputs.size()) {
            throw new IOException("Unexpected Ollama embeddings array size (expected " + inputs.size()
                    + ", got " + embeddingsNode.size() + ")");
        }

        List<float[]> results = new ArrayList<>(inputs.size());
        for (JsonNode vecNode : embeddingsNode) {
            int rawDim = vecNode.size();
            int sliceDim = Math.min(rawDim, targetDims);
            float[] raw = new float[sliceDim];
            for (int i = 0; i < sliceDim; i++) {
                raw[i] = (float) vecNode.get(i).asDouble();
            }
            results.add(sliceAndL2Normalize(raw, sliceDim));
        }
        return results;
    }

    /**
     * Applies Matryoshka dimension slicing followed by L2 unit normalization so cosine similarity
     * remains well-calibrated in Meilisearch's Arroy vector index.
     */
    public static float[] sliceAndL2Normalize(float[] vector, int targetDims) {
        int len = Math.min(vector.length, targetDims);
        float[] out = new float[len];
        double sumSq = 0.0;
        for (int i = 0; i < len; i++) {
            float v = vector[i];
            out[i] = v;
            sumSq += (double) v * v;
        }
        double norm = Math.sqrt(sumSq);
        if (norm > 1e-12) {
            for (int i = 0; i < len; i++) {
                out[i] = (float) (out[i] / norm);
            }
        }
        return out;
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) {
            return "http://localhost:11434";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
