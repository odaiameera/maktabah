package org.booklore.service.search.index;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.service.search.client.MeilisearchClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
@RequiredArgsConstructor
public class MeilisearchSchemaInitializer {

    public static final String INDEX_BOOKS = "maktabah_books";
    public static final String INDEX_PASSAGES = "maktabah_passages";
    public static final String INDEX_NOTES = "maktabah_notes";
    public static final String EMBEDDER_NAME = "maktabah_vec";

    private final MeilisearchClient meilisearchClient;
    private final AppProperties appProperties;
    private final AtomicInteger initializedDimensions = new AtomicInteger(-1);

    public synchronized boolean ensureInitialized() {
        AppProperties.Search cfg = appProperties.getSearch();
        if (!cfg.isEnabled()) {
            return false;
        }
        int targetDims = Math.max(64, cfg.getVectorDimensions());
        if (initializedDimensions.get() == targetDims) {
            return true;
        }
        if (!meilisearchClient.isHealthy()) {
            return false;
        }

        try {
            long t1 = meilisearchClient.ensureIndex(INDEX_BOOKS, "id");
            long t2 = meilisearchClient.ensureIndex(INDEX_PASSAGES, "id");
            long t3 = meilisearchClient.ensureIndex(INDEX_NOTES, "id");
            meilisearchClient.waitForTask(t1, Duration.ofSeconds(15));
            meilisearchClient.waitForTask(t2, Duration.ofSeconds(15));
            meilisearchClient.waitForTask(t3, Duration.ofSeconds(15));

            Map<String, Object> embedders = buildUserProvidedEmbedder(targetDims);
            List<Map<String, Object>> localized = List.of(Map.of(
                    "locales", List.of("ara", "eng"),
                    "attributePatterns", List.of("*")
            ));

            // 1. maktabah_books settings
            Map<String, Object> booksSettings = new LinkedHashMap<>();
            booksSettings.put("searchableAttributes", List.of(
                    "title", "titleStandard", "titleLoose",
                    "authors", "authorsStandard", "authorsLoose",
                    "seriesName", "subtitle",
                    "tags", "categories", "moods",
                    "description", "descriptionStandard",
                    "isbn13", "isbn10", "publisher"
            ));
            booksSettings.put("filterableAttributes", List.of(
                    "bookId", "libraryId", "authors", "categories", "categoriesLower",
                    "tags", "tagsLower", "moods", "moodsLower", "contentRatingLower",
                    "language", "bookTypes", "publishedYear", "ageRating", "hasAgeRating"
            ));
            booksSettings.put("sortableAttributes", List.of("publishedYear", "addedOnEpoch"));
            booksSettings.put("localizedAttributes", localized);
            booksSettings.put("embedders", embedders);

            // 2. maktabah_passages settings (with formatRank:desc tie-breaker for distinct: "bookId")
            Map<String, Object> passagesSettings = new LinkedHashMap<>();
            passagesSettings.put("searchableAttributes", List.of(
                    "text", "textStandard", "textLoose",
                    "chapterTitle", "chapterTitleStandard",
                    "bookTitle", "authors"
            ));
            passagesSettings.put("filterableAttributes", List.of(
                    "bookId", "bookFileId", "libraryId", "bookType", "isPrimaryFormat",
                    "pageNumber", "spineIndex", "categoriesLower", "tagsLower",
                    "moodsLower", "contentRatingLower", "ageRating", "hasAgeRating", "language"
            ));
            passagesSettings.put("rankingRules", List.of(
                    "words", "typo", "proximity", "attribute", "sort", "exactness", "formatRank:desc"
            ));
            passagesSettings.put("localizedAttributes", localized);
            passagesSettings.put("embedders", embedders);

            // 3. maktabah_notes settings
            Map<String, Object> notesSettings = new LinkedHashMap<>();
            notesSettings.put("searchableAttributes", List.of(
                    "note", "noteStandard", "noteLoose",
                    "selectedText", "selectedTextStandard", "selectedTextLoose",
                    "chapterTitle", "bookTitle"
            ));
            notesSettings.put("filterableAttributes", List.of(
                    "userId", "bookId", "libraryId", "sourceType", "sourceEntityId",
                    "categoriesLower", "tagsLower", "moodsLower",
                    "contentRatingLower", "ageRating", "hasAgeRating"
            ));
            notesSettings.put("sortableAttributes", List.of("updatedAtEpoch"));
            notesSettings.put("localizedAttributes", localized);
            notesSettings.put("embedders", embedders);

            long s1 = meilisearchClient.updateSettings(INDEX_BOOKS, booksSettings);
            long s2 = meilisearchClient.updateSettings(INDEX_PASSAGES, passagesSettings);
            long s3 = meilisearchClient.updateSettings(INDEX_NOTES, notesSettings);
            meilisearchClient.waitForTask(s1, Duration.ofSeconds(30));
            meilisearchClient.waitForTask(s2, Duration.ofSeconds(30));
            meilisearchClient.waitForTask(s3, Duration.ofSeconds(30));

            initializedDimensions.set(targetDims);
            log.info("Initialized Meilisearch indexes ({}, {}, {}) with float32 embedder '{}' ({} dims, binaryQuantized=false)",
                    INDEX_BOOKS, INDEX_PASSAGES, INDEX_NOTES, EMBEDDER_NAME, targetDims);
            return true;
        } catch (Exception e) {
            log.warn("Could not initialize Meilisearch schema yet: {}", e.getMessage());
            return false;
        }
    }

    public void resetInitializationState() {
        initializedDimensions.set(-1);
    }

    private static Map<String, Object> buildUserProvidedEmbedder(int dimensions) {
        Map<String, Object> embedder = new LinkedHashMap<>();
        embedder.put("source", "userProvided");
        embedder.put("dimensions", dimensions);
        // Deliberately false: Meilisearch advises against binary quantization under 512 dims
        embedder.put("binaryQuantized", false);
        return Map.of(EMBEDDER_NAME, embedder);
    }
}
