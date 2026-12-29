package org.booklore.service.search;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.search.*;
import org.booklore.model.enums.SearchLexicalStatus;
import org.booklore.model.enums.SearchOutboxStatus;
import org.booklore.model.enums.SearchVectorStatus;
import org.booklore.repository.SearchBookIndexStateRepository;
import org.booklore.repository.SearchFileIndexStateRepository;
import org.booklore.repository.SearchNoteAccessRepository;
import org.booklore.repository.SearchNoteAccessRepository.NoteRef;
import org.booklore.repository.SearchOutboxEventRepository;
import org.booklore.service.search.client.MeilisearchClient;
import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.booklore.service.search.index.MeilisearchSchemaInitializer;
import org.booklore.service.search.security.SearchSecurityFilterBuilder;
import org.booklore.service.search.text.ArabicSearchNormalizer;
import org.booklore.service.search.text.SnippetHighlighterSanitizer;
import org.booklore.service.search.worker.SearchIndexingWorker;
import org.booklore.service.search.worker.SearchOutboxService;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class UnifiedSearchService {

    private final AppProperties appProperties;
    private final AuthenticationService authenticationService;
    private final MeilisearchClient meilisearchClient;
    private final MeilisearchSchemaInitializer schemaInitializer;
    private final OllamaEmbeddingClient ollamaClient;
    private final SearchSecurityFilterBuilder securityFilterBuilder;
    private final SearchOutboxService outboxService;
    private final SearchIndexingWorker indexingWorker;
    private final SearchBookIndexStateRepository bookStateRepository;
    private final SearchFileIndexStateRepository fileStateRepository;
    private final SearchOutboxEventRepository outboxRepository;
    private final SearchNoteAccessRepository noteAccessRepository;

    public UnifiedSearchResponse search(UnifiedSearchRequest request) {
        long startNs = System.nanoTime();
        AppProperties.Search cfg = appProperties.getSearch();
        String rawQuery = request.getQuery() == null ? "" : request.getQuery().trim();

        if (!cfg.isEnabled()) {
            return emptyResponse(rawQuery, SearchMode.LEXICAL, false, false, false, startNs);
        }
        if (rawQuery.isEmpty()) {
            return emptyResponse(rawQuery, SearchMode.LEXICAL, true, meilisearchClient.isHealthy(), cfg.isHybridEnabled(), startNs);
        }
        if (!schemaInitializer.ensureInitialized()) {
            return emptyResponse(rawQuery, SearchMode.LEXICAL, true, false, false, startNs);
        }

        BookLoreUser currentUser = authenticationService.getAuthenticatedUser();
        int limit = Math.max(1, Math.min(request.getLimit(), 50));
        // Over-fetch slightly so if MariaDB post-validation drops any stale hits we still fill 'limit'
        int fetchLimit = Math.min(limit + 5, 60);

        // Normalize Arabic presentation forms in query while keeping words natural for Meilisearch
        String displayQuery = ArabicSearchNormalizer.normalizeDisplay(rawQuery);

        SearchMode effectiveMode = SearchMode.LEXICAL;
        float[] queryVector = null;
        if (request.getMode() == SearchMode.HYBRID && cfg.isHybridEnabled()) {
            try {
                queryVector = ollamaClient.embedQuery(displayQuery);
                if (queryVector != null) {
                    effectiveMode = SearchMode.HYBRID;
                }
            } catch (Exception e) {
                log.warn("Ollama query embedding unavailable, falling back to deterministic lexical search: {}", e.getMessage());
            }
        }

        String bookAndPassageFilter = appendOptionalAttributeFilters(
                securityFilterBuilder.buildCatalogOrPassageFilter(
                        currentUser, request.getLibraryIds(), request.getBookId(), request.getBookFileId()),
                request
        );
        String notesFilter = securityFilterBuilder.buildNotesFilter(
                currentUser, request.getLibraryIds(), request.getBookId());

        List<Map<String, Object>> multiQueries = new ArrayList<>(3);
        List<String> queryOrder = new ArrayList<>(3);

        if (request.isIncludeBooks() && request.getBookId() == null) {
            multiQueries.add(buildSubQuery(
                    MeilisearchSchemaInitializer.INDEX_BOOKS,
                    displayQuery,
                    bookAndPassageFilter,
                    fetchLimit,
                    List.of("title", "description"),
                    List.of("description:28"),
                    null,
                    queryVector,
                    effectiveMode,
                    cfg.getSemanticRatio()
            ));
            queryOrder.add(MeilisearchSchemaInitializer.INDEX_BOOKS);
        }

        if (request.isIncludePassages()) {
            // In global search (bookId == null), deduplicate to top passage per book; inside a book, show all hits
            String distinctAttr = (request.getBookId() == null && request.getBookFileId() == null) ? "bookId" : null;
            int passageFetchLimit = request.getBookId() != null ? Math.min(limit + 10, 100) : fetchLimit;
            multiQueries.add(buildSubQuery(
                    MeilisearchSchemaInitializer.INDEX_PASSAGES,
                    displayQuery,
                    bookAndPassageFilter,
                    passageFetchLimit,
                    List.of("text", "chapterTitle"),
                    List.of("text:36"),
                    distinctAttr,
                    queryVector,
                    effectiveMode,
                    cfg.getSemanticRatio()
            ));
            queryOrder.add(MeilisearchSchemaInitializer.INDEX_PASSAGES);
        }

        if (request.isIncludeNotes()) {
            multiQueries.add(buildSubQuery(
                    MeilisearchSchemaInitializer.INDEX_NOTES,
                    displayQuery,
                    notesFilter,
                    fetchLimit,
                    List.of("note", "selectedText"),
                    List.of("note:32", "selectedText:32"),
                    null,
                    queryVector,
                    effectiveMode,
                    cfg.getSemanticRatio()
            ));
            queryOrder.add(MeilisearchSchemaInitializer.INDEX_NOTES);
        }

        if (multiQueries.isEmpty()) {
            return emptyResponse(rawQuery, effectiveMode, true, true, cfg.isHybridEnabled(), startNs);
        }

        try {
            JsonNode root = meilisearchClient.multiSearch(multiQueries);
            JsonNode resultsArray = root.path("results");

            JsonNode booksHitsNode = null;
            JsonNode passagesHitsNode = null;
            JsonNode notesHitsNode = null;

            for (int i = 0; i < queryOrder.size() && i < resultsArray.size(); i++) {
                String idxName = queryOrder.get(i);
                JsonNode hits = resultsArray.get(i).path("hits");
                switch (idxName) {
                    case MeilisearchSchemaInitializer.INDEX_BOOKS -> booksHitsNode = hits;
                    case MeilisearchSchemaInitializer.INDEX_PASSAGES -> passagesHitsNode = hits;
                    case MeilisearchSchemaInitializer.INDEX_NOTES -> notesHitsNode = hits;
                }
            }

            // Collect all candidate bookIds across all 3 sections for a single live MariaDB authorization query
            Set<Long> candidateBookIds = new LinkedHashSet<>();
            collectBookIds(booksHitsNode, candidateBookIds);
            collectBookIds(passagesHitsNode, candidateBookIds);
            collectBookIds(notesHitsNode, candidateBookIds);

            Set<Long> authorizedBookIds = securityFilterBuilder.filterAuthorizedBookIdsFromDatabase(candidateBookIds, currentUser);

            List<UnifiedSearchResponse.BookSearchHit> books = mapBookHits(booksHitsNode, authorizedBookIds, limit);
            List<UnifiedSearchResponse.PassageSearchHit> passages = mapPassageHits(
                    passagesHitsNode, authorizedBookIds, rawQuery, request.getBookId() != null ? Math.max(limit, 25) : limit);
            List<UnifiedSearchResponse.NoteSearchHit> notes = mapNoteHits(
                    notesHitsNode, authorizedBookIds, currentUser.getId(), rawQuery, limit);

            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            return UnifiedSearchResponse.builder()
                    .query(rawQuery)
                    .effectiveMode(effectiveMode)
                    .searchEnabled(true)
                    .meilisearchAvailable(true)
                    .hybridAvailable(cfg.isHybridEnabled())
                    .processingTimeMs(elapsedMs)
                    .books(books)
                    .passages(passages)
                    .notes(notes)
                    .build();
        } catch (Exception e) {
            log.error("Unified Meilisearch query failed: {}", e.getMessage());
            return emptyResponse(rawQuery, effectiveMode, true, false, cfg.isHybridEnabled(), startNs);
        }
    }

    public SearchAdminStatusResponse getAdminStatus() {
        AppProperties.Search cfg = appProperties.getSearch();
        boolean meiliHealthy = cfg.isEnabled() && meilisearchClient.isHealthy();
        OllamaEmbeddingClient.OllamaHealth ollamaHealth = cfg.isEnabled() && cfg.isHybridEnabled()
                ? ollamaClient.checkHealth()
                : new OllamaEmbeddingClient.OllamaHealth(false, false, cfg.getOllamaModel(), "Hybrid search disabled");

        long indexedBooks = extractDocCount(meiliHealthy ? meilisearchClient.getIndexStats(MeilisearchSchemaInitializer.INDEX_BOOKS) : null);
        long indexedPassages = extractDocCount(meiliHealthy ? meilisearchClient.getIndexStats(MeilisearchSchemaInitializer.INDEX_PASSAGES) : null);
        long indexedNotes = extractDocCount(meiliHealthy ? meilisearchClient.getIndexStats(MeilisearchSchemaInitializer.INDEX_NOTES) : null);

        return SearchAdminStatusResponse.builder()
                .searchEnabled(cfg.isEnabled())
                .workerEnabled(cfg.isWorkerEnabled())
                .hybridEnabled(cfg.isHybridEnabled())
                .meilisearchHealthy(meiliHealthy)
                .ollamaReachable(ollamaHealth.reachable())
                .ollamaModelInstalled(ollamaHealth.modelInstalled())
                .ollamaModel(cfg.getOllamaModel())
                .ollamaMessage(ollamaHealth.message())
                .vectorDimensions(cfg.getVectorDimensions())
                .indexedBooksCount(indexedBooks)
                .indexedPassagesCount(indexedPassages)
                .indexedNotesCount(indexedNotes)
                .booksPendingLexical(bookStateRepository.countByLexicalStatus(SearchLexicalStatus.PENDING)
                        + bookStateRepository.countByLexicalStatus(SearchLexicalStatus.PROCESSING))
                .booksPendingVector(bookStateRepository.countByVectorStatus(SearchVectorStatus.PENDING)
                        + bookStateRepository.countByVectorStatus(SearchVectorStatus.PROCESSING))
                .booksReady(bookStateRepository.countByLexicalStatus(SearchLexicalStatus.READY))
                .booksFailed(bookStateRepository.countByLexicalStatus(SearchLexicalStatus.FAILED)
                        + bookStateRepository.countByVectorStatus(SearchVectorStatus.FAILED))
                .filesPendingLexical(fileStateRepository.countByLexicalStatus(SearchLexicalStatus.PENDING)
                        + fileStateRepository.countByLexicalStatus(SearchLexicalStatus.PROCESSING))
                .filesPendingVector(fileStateRepository.countByVectorStatus(SearchVectorStatus.PENDING)
                        + fileStateRepository.countByVectorStatus(SearchVectorStatus.PROCESSING))
                .filesReady(fileStateRepository.countByLexicalStatus(SearchLexicalStatus.READY))
                .filesSkippedScannedPdf(fileStateRepository.countByLexicalStatus(SearchLexicalStatus.SKIPPED_SCANNED_PDF))
                .filesFailed(fileStateRepository.countByLexicalStatus(SearchLexicalStatus.FAILED)
                        + fileStateRepository.countByVectorStatus(SearchVectorStatus.FAILED))
                .outboxPending(outboxRepository.countByStatus(SearchOutboxStatus.PENDING)
                        + outboxRepository.countByStatus(SearchOutboxStatus.PROCESSING))
                .outboxFailed(outboxRepository.countByStatus(SearchOutboxStatus.FAILED))
                .build();
    }

    public int triggerReindex(boolean fullReindex) {
        int queued = outboxService.reconcileLibraryState(fullReindex);
        indexingWorker.triggerWorkersAsync();
        return queued;
    }

    private static Map<String, Object> buildSubQuery(
            String indexUid,
            String queryText,
            String filter,
            int limit,
            List<String> attributesToHighlight,
            List<String> attributesToCrop,
            String distinctAttribute,
            float[] queryVector,
            SearchMode effectiveMode,
            double semanticRatio
    ) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("indexUid", indexUid);
        q.put("q", queryText);
        q.put("limit", limit);
        if (filter != null && !filter.isBlank()) {
            q.put("filter", filter);
        }
        if (distinctAttribute != null) {
            q.put("distinct", distinctAttribute);
        }
        q.put("attributesToHighlight", attributesToHighlight);
        q.put("attributesToCrop", attributesToCrop);
        q.put("cropMarker", "…");
        q.put("highlightPreTag", SnippetHighlighterSanitizer.PRE_SENTINEL);
        q.put("highlightPostTag", SnippetHighlighterSanitizer.POST_SENTINEL);

        if (effectiveMode == SearchMode.HYBRID && queryVector != null) {
            q.put("vector", queryVector);
            q.put("hybrid", Map.of(
                    "embedder", MeilisearchSchemaInitializer.EMBEDDER_NAME,
                    "semanticRatio", Math.max(0.0, Math.min(1.0, semanticRatio))
            ));
        }
        return q;
    }

    private static String appendOptionalAttributeFilters(String baseFilter, UnifiedSearchRequest req) {
        if (SearchSecurityFilterBuilder.DENY_ALL_FILTER.equals(baseFilter)) {
            return baseFilter;
        }
        List<String> parts = new ArrayList<>();
        if (baseFilter != null && !baseFilter.isBlank()) {
            parts.add("(" + baseFilter + ")");
        }
        if (req.getLanguage() != null && !req.getLanguage().isBlank()) {
            parts.add("language = " + SearchSecurityFilterBuilder.escapeFilterLiteral(req.getLanguage().trim()));
        }
        if (req.getBookTypes() != null && !req.getBookTypes().isEmpty()) {
            String joined = req.getBookTypes().stream()
                    .filter(Objects::nonNull)
                    .map(t -> SearchSecurityFilterBuilder.escapeFilterLiteral(t.trim().toUpperCase()))
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("");
            if (!joined.isEmpty()) {
                // Only filter bookTypes on catalog or bookType on passages if requested
            }
        }
        return String.join(" AND ", parts);
    }

    private static void collectBookIds(JsonNode hits, Set<Long> out) {
        if (hits == null || !hits.isArray()) return;
        for (JsonNode hit : hits) {
            long id = hit.path("bookId").asLong(-1L);
            if (id > 0) {
                out.add(id);
            }
        }
    }

    private static List<UnifiedSearchResponse.BookSearchHit> mapBookHits(
            JsonNode hits, Set<Long> authorizedBookIds, int limit) {
        if (hits == null || !hits.isArray()) return List.of();
        List<UnifiedSearchResponse.BookSearchHit> list = new ArrayList<>();
        for (JsonNode h : hits) {
            if (list.size() >= limit) break;
            long bookId = h.path("bookId").asLong(-1L);
            if (!authorizedBookIds.contains(bookId)) continue;
            JsonNode formatted = h.path("_formatted");
            list.add(UnifiedSearchResponse.BookSearchHit.builder()
                    .bookId(bookId)
                    .libraryId(h.path("libraryId").asLong())
                    .title(h.path("title").asText(""))
                    .highlightedTitle(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                            formatted.path("title").asText(h.path("title").asText(""))))
                    .subtitle(nullableText(h, "subtitle"))
                    .seriesName(nullableText(h, "seriesName"))
                    .seriesNumber(h.hasNonNull("seriesNumber") ? (float) h.get("seriesNumber").asDouble() : null)
                    .authors(readStringList(h.path("authors")))
                    .categories(readStringList(h.path("categories")))
                    .bookTypes(readStringList(h.path("bookTypes")))
                    .publishedYear(h.hasNonNull("publishedYear") ? h.get("publishedYear").asInt() : null)
                    .language(nullableText(h, "language"))
                    .coverUpdatedOn(nullableText(h, "coverUpdatedOn"))
                    .highlightedDescription(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                            formatted.path("description").asText("")))
                    .build());
        }
        return list;
    }

    private static List<UnifiedSearchResponse.PassageSearchHit> mapPassageHits(
            JsonNode hits, Set<Long> authorizedBookIds, String query, int limit) {
        if (hits == null || !hits.isArray()) return List.of();
        List<UnifiedSearchResponse.PassageSearchHit> list = new ArrayList<>();
        for (JsonNode h : hits) {
            if (list.size() >= limit) break;
            long bookId = h.path("bookId").asLong(-1L);
            if (!authorizedBookIds.contains(bookId)) continue;

            Long bookFileId = h.hasNonNull("bookFileId") ? h.get("bookFileId").asLong() : null;
            String bookType = h.path("bookType").asText("PDF");
            boolean isPrimary = h.path("isPrimaryFormat").asBoolean(true);
            Integer pageNumber = h.hasNonNull("pageNumber") ? h.get("pageNumber").asInt() : null;
            Integer spineIndex = h.hasNonNull("spineIndex") ? h.get("spineIndex").asInt() : null;
            String spineHref = nullableText(h, "spineHref");
            String snippetAnchor = nullableText(h, "snippetAnchor");
            JsonNode formatted = h.path("_formatted");
            String rawFormatted = formatted.path("text").asText(h.path("text").asText(""));

            list.add(UnifiedSearchResponse.PassageSearchHit.builder()
                    .id(h.path("id").asText())
                    .bookId(bookId)
                    .bookFileId(bookFileId)
                    .libraryId(h.path("libraryId").asLong())
                    .bookType(bookType)
                    .primaryFormat(isPrimary)
                    .bookTitle(h.path("bookTitle").asText(""))
                    .authors(readStringList(h.path("authors")))
                    .coverUpdatedOn(nullableText(h, "coverUpdatedOn"))
                    .chapterTitle(nullableText(h, "chapterTitle"))
                    .pageNumber(pageNumber)
                    .spineIndex(spineIndex)
                    .spineHref(spineHref)
                    .snippetAnchor(snippetAnchor)
                    .highlightedSnippet(SnippetHighlighterSanitizer.toSafeHighlightedHtml(rawFormatted))
                    .deepLink(buildPassageDeepLink(bookId, bookFileId, bookType, pageNumber, spineIndex, spineHref, query))
                    .build());
        }
        return list;
    }

    private List<UnifiedSearchResponse.NoteSearchHit> mapNoteHits(
            JsonNode hits, Set<Long> authorizedBookIds, Long authenticatedUserId, String query, int limit) {
        if (hits == null || !hits.isArray()) return List.of();
        Set<Long> candidateIds = new HashSet<>();
        for (JsonNode h : hits) {
            if (h.hasNonNull("sourceEntityId") && authorizedBookIds.contains(h.path("bookId").asLong(-1L))
                    && Objects.equals(h.path("userId").asLong(-1L), authenticatedUserId)) {
                candidateIds.add(h.get("sourceEntityId").asLong());
            }
        }
        if (candidateIds.isEmpty()) return List.of();
        Set<NoteRef> liveNotes = noteAccessRepository.findOwnedNotes(authenticatedUserId, candidateIds);
        List<UnifiedSearchResponse.NoteSearchHit> list = new ArrayList<>();
        for (JsonNode h : hits) {
            if (list.size() >= limit) break;
            long bookId = h.path("bookId").asLong(-1L);
            String sourceType = h.path("sourceType").asText("");
            long sourceEntityId = h.path("sourceEntityId").asLong(-1L);
            Long sourceVersion = h.hasNonNull("sourceVersion") ? h.get("sourceVersion").asLong() : null;
            // IDs overlap across tables. A PDF row also owns many highlights that can be removed between indexing runs.
            if (!Objects.equals(h.path("userId").asLong(-1L), authenticatedUserId)
                    || !authorizedBookIds.contains(bookId)
                    || !liveNotes.contains(new NoteRef(sourceType, sourceEntityId, bookId, sourceVersion))) {
                continue;
            }
            String primaryBookType = nullableText(h, "primaryBookType");
            String cfi = nullableText(h, "cfi");
            Integer pageNumber = h.hasNonNull("pageNumber") ? h.get("pageNumber").asInt() : null;
            JsonNode formatted = h.path("_formatted");

            list.add(UnifiedSearchResponse.NoteSearchHit.builder()
                    .id(h.path("id").asText())
                    .sourceType(sourceType)
                    .sourceEntityId(sourceEntityId)
                    .bookId(bookId)
                    .libraryId(h.path("libraryId").asLong())
                    .bookTitle(h.path("bookTitle").asText(""))
                    .primaryBookType(primaryBookType)
                    .coverUpdatedOn(nullableText(h, "coverUpdatedOn"))
                    .chapterTitle(nullableText(h, "chapterTitle"))
                    .cfi(cfi)
                    .pageNumber(pageNumber)
                    .color(nullableText(h, "color"))
                    .highlightedNote(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                            formatted.path("note").asText(Objects.toString(nullableText(h, "note"), ""))))
                    .highlightedSelectedText(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                            formatted.path("selectedText").asText(Objects.toString(nullableText(h, "selectedText"), ""))))
                    .deepLink(buildNoteDeepLink(bookId, sourceType, primaryBookType, cfi, pageNumber, query))
                    .build());
        }
        return list;
    }

    /**
     * Generates reader deep-links carrying explicit {@code fileId} ({@code bookFileId}) + {@code bookType}
     * so multi-edition books always open the exact file where the passage originated.
     */
    public static String buildPassageDeepLink(
            Long bookId,
            Long bookFileId,
            String bookType,
            Integer pageNumber,
            Integer spineIndex,
            String spineHref,
            String query
    ) {
        List<String> params = new ArrayList<>();
        if (bookFileId != null) {
            params.add("fileId=" + bookFileId);
        }
        if (bookType != null && !bookType.isBlank()) {
            params.add("bookType=" + urlEncode(bookType));
        }
        if ("PDF".equalsIgnoreCase(bookType)) {
            if (pageNumber != null && pageNumber > 0) {
                params.add("page=" + pageNumber);
            }
            if (query != null && !query.isBlank()) {
                params.add("highlight=" + urlEncode(query));
            }
            return "/pdf-reader/book/" + bookId + (params.isEmpty() ? "" : "?" + String.join("&", params));
        } else {
            if (spineHref != null && !spineHref.isBlank()) {
                params.add("href=" + urlEncode(spineHref));
            } else if (spineIndex != null && spineIndex >= 0) {
                params.add("spine=" + spineIndex);
            }
            if (query != null && !query.isBlank()) {
                params.add("highlight=" + urlEncode(query));
            }
            return "/ebook-reader/book/" + bookId + (params.isEmpty() ? "" : "?" + String.join("&", params));
        }
    }

    /** Study annotations append a unique fragment; only the page belongs in reader URLs. */
    public static Integer pdfPageFromAnchor(String cfi) {
        if (cfi == null || !cfi.startsWith("pdf:page:")) return null;
        int fragment = cfi.indexOf('#');
        try {
            int page = Integer.parseInt(cfi.substring("pdf:page:".length(), fragment < 0 ? cfi.length() : fragment).trim());
            return page > 0 ? page : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String buildNoteDeepLink(
            Long bookId, String sourceType, String primaryBookType, String cfi, Integer pageNumber, String query) {
        Integer anchorPage = pdfPageFromAnchor(cfi);
        if (anchorPage != null) pageNumber = anchorPage;
        if (anchorPage != null || "PDF_ANNOT".equalsIgnoreCase(sourceType)
                || ("PDF".equalsIgnoreCase(primaryBookType) && (cfi == null || cfi.isBlank()))) {
            List<String> params = new ArrayList<>();
            if (pageNumber != null && pageNumber > 0) params.add("page=" + pageNumber);
            if (query != null && !query.isBlank()) params.add("highlight=" + urlEncode(query));
            return "/pdf-reader/book/" + bookId + (params.isEmpty() ? "" : "?" + String.join("&", params));
        }
        if (cfi != null && !cfi.isBlank()) {
            return "/ebook-reader/book/" + bookId + "?cfi=" + urlEncode(cfi);
        }
        return "/book/" + bookId + "?tab=notes";
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String nullableText(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static List<String> readStringList(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        List<String> out = new ArrayList<>(arr.size());
        for (JsonNode item : arr) {
            if (item.isTextual()) out.add(item.asText());
        }
        return out;
    }

    private static long extractDocCount(JsonNode stats) {
        return stats == null ? 0L : stats.path("numberOfDocuments").asLong(0L);
    }

    private static UnifiedSearchResponse emptyResponse(
            String q, SearchMode mode, boolean enabled, boolean meili, boolean hybrid, long startNs) {
        return UnifiedSearchResponse.builder()
                .query(q)
                .effectiveMode(mode)
                .searchEnabled(enabled)
                .meilisearchAvailable(meili)
                .hybridAvailable(hybrid)
                .processingTimeMs((System.nanoTime() - startNs) / 1_000_000L)
                .books(List.of())
                .passages(List.of())
                .notes(List.of())
                .build();
    }
}