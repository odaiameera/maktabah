package org.booklore.service.study;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.model.dto.study.StudyActionType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Local Ollama chat client for Maktabah's Study Companion (Explain, Translate, Summarize, Flashcards).
 * Auto-discovers installed generative models on the user's Ollama server while filtering out
 * embedding-only models such as {@code nomic-embed-text-v2-moe}.
 */
@Slf4j
@Component
public class OllamaStudyChatClient {

    private static final String CACHE_KEY = "models";
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Cache<String, List<String>> modelListCache;

    public OllamaStudyChatClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.modelListCache = Caffeine.newBuilder()
                .maximumSize(4)
                .expireAfterWrite(Duration.ofSeconds(45))
                .build();
    }

    public List<String> discoverChatModels() {
        List<String> cached = modelListCache.getIfPresent(CACHE_KEY);
        if (cached != null) {
            return cached;
        }
        String baseUrl = trimTrailingSlash(appProperties.getSearch().getOllamaUrl());
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/tags"))
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode models = root.path("models");
            List<String> chatModels = new ArrayList<>();
            if (models.isArray()) {
                for (JsonNode m : models) {
                    String name = m.path("name").asText("").trim();
                    if (!name.isEmpty() && !isEmbeddingModel(name)) {
                        chatModels.add(name);
                    }
                }
            }
            modelListCache.put(CACHE_KEY, chatModels);
            return chatModels;
        } catch (Exception e) {
            log.debug("Ollama /api/tags unavailable for study companion: {}", e.getMessage());
            return List.of();
        }
    }

    public String resolveActiveChatModel(String preferredModel) {
        String configured = appProperties.getSearch().getOllamaChatModel();
        List<String> installed = discoverChatModels();
        if (preferredModel != null && !preferredModel.isBlank() && installed.contains(preferredModel.trim())) {
            return preferredModel.trim();
        }
        if (configured != null && !configured.isBlank()) {
            String name = configured.trim();
            if (installed.contains(name)) return name;
            return installed.contains(name + ":latest") ? name + ":latest" : null;
        }
        return installed.isEmpty() ? null : installed.getFirst();
    }

    public String generateStudyAid(
            String model,
            StudyActionType action,
            String bookTitle,
            String authors,
            String chapterTitle,
            String passage,
            String targetLanguage
    ) throws IOException, InterruptedException {
        String baseUrl = trimTrailingSlash(appProperties.getSearch().getOllamaUrl());
        String systemPrompt = buildSystemPrompt(action, targetLanguage);
        String userPrompt = buildUserPrompt(bookTitle, authors, chapterTitle, passage);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));
        payload.put("options", Map.of("temperature", 0.3));

        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(75))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Ollama /api/chat returned HTTP " + resp.statusCode() + ": " + resp.body());
        }
        JsonNode root = objectMapper.readTree(resp.body());
        return root.path("message").path("content").asText("").trim();
    }

    static boolean isEmbeddingModel(String modelName) {
        String lower = modelName.toLowerCase();
        return lower.contains("embed")
                || lower.startsWith("bge-")
                || lower.startsWith("all-minilm")
                || lower.startsWith("snowflake-arctic-embed")
                || lower.startsWith("mxbai-embed");
    }

    private static String buildSystemPrompt(StudyActionType action, String targetLanguage) {
        boolean hasArabicLang = targetLanguage != null && targetLanguage.toLowerCase().startsWith("ar");
        return switch (action) {
            case EXPLAIN -> """
                    You are Maktabah's scholarly reading companion. Explain the selected book passage clearly and accurately.
                    - Unpack dense terminology, classical or literary phrasing, and historical/intellectual context.
                    - Respond in the same language as the passage unless requested otherwise, keeping formatting clean in Markdown bullet points.
                    - Stay grounded in the passage without inventing unsupported facts.
                    """;
            case TRANSLATE -> hasArabicLang
                    ? """
                    You are an expert literary and scholarly translator. Translate the passage into clear, natural Arabic (فصحى واضحة), preserving key technical terms in parentheses where helpful.
                    """
                    : """
                    You are an expert literary and scholarly translator. If the passage is in Arabic (or another non-English language), translate it into clear, idiomatic English while noting key classical/technical terms briefly. If the passage is in English, translate it into clear Modern Standard Arabic (العربية الفصحى).
                    """;
            case SUMMARIZE -> """
                    You are Maktabah's active-reading assistant. Distill the core thesis and 2–4 key takeaways of the selected passage in concise Markdown bullets. Match the language of the passage.
                    """;
            case FLASHCARDS -> """
                    You are Maktabah's active-recall study assistant. Create 3 concise, high-signal Question & Answer study cards from the passage in Markdown format:
                    **Q1:** ...
                    **A1:** ...
                    Match the language of the passage.
                    """;
        };
    }

    private static String buildUserPrompt(String bookTitle, String authors, String chapterTitle, String passage) {
        StringBuilder sb = new StringBuilder();
        if (bookTitle != null && !bookTitle.isBlank()) {
            sb.append("Book: ").append(bookTitle);
            if (authors != null && !authors.isBlank()) {
                sb.append(" by ").append(authors);
            }
            sb.append('\n');
        }
        if (chapterTitle != null && !chapterTitle.isBlank()) {
            sb.append("Section: ").append(chapterTitle).append('\n');
        }
        sb.append("\nSelected Passage:\n\"\"\"\n").append(passage).append("\n\"\"\"");
        return sb.toString();
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) return "http://localhost:11434";
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}