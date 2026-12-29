package org.booklore.service.study;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.search.SearchMode;
import org.booklore.model.dto.search.UnifiedSearchResponse;
import org.booklore.model.dto.study.*;
import org.booklore.model.entity.*;
import org.booklore.repository.AnnotationRepository;
import org.booklore.repository.BookNoteRepository;
import org.booklore.repository.BookNoteV2Repository;
import org.booklore.repository.BookRepository;
import org.booklore.service.search.UnifiedSearchService;
import org.booklore.service.search.client.MeilisearchClient;
import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.booklore.service.search.index.MeilisearchSchemaInitializer;
import org.booklore.service.search.security.SearchSecurityFilterBuilder;
import org.booklore.service.search.text.ArabicSearchNormalizer;
import org.booklore.service.search.text.SnippetHighlighterSanitizer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class StudyCompanionService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AppProperties appProperties;
    private final AuthenticationService authenticationService;
    private final MeilisearchClient meilisearchClient;
    private final MeilisearchSchemaInitializer schemaInitializer;
    private final OllamaEmbeddingClient ollamaEmbeddingClient;
    private final OllamaStudyChatClient ollamaChatClient;
    private final SearchSecurityFilterBuilder securityFilterBuilder;
    private final BookRepository bookRepository;
    private final AnnotationRepository annotationRepository;
    private final BookNoteV2Repository bookNoteV2Repository;
    private final BookNoteRepository bookNoteRepository;

    public StudyCapabilitiesResponse getCapabilities() {
        AppProperties.Search cfg = appProperties.getSearch();
        boolean meiliOk = cfg.isEnabled() && meilisearchClient.isHealthy();
        OllamaEmbeddingClient.OllamaHealth embedHealth = cfg.isEnabled() && cfg.isHybridEnabled()
                ? ollamaEmbeddingClient.checkHealth()
                : new OllamaEmbeddingClient.OllamaHealth(false, false, cfg.getOllamaModel(), "Disabled");

        List<String> chatModels = ollamaChatClient.discoverChatModels();
        String activeChat = ollamaChatClient.resolveActiveChatModel(null);
        boolean relatedOk = meiliOk && embedHealth.reachable() && embedHealth.modelInstalled();
        boolean tutorOk = activeChat != null && !activeChat.isBlank();

        String hint = null;
        if (!tutorOk) {
            hint = "Pull a local chat model in Ollama (e.g. ollama pull qwen2.5:7b) to unlock AI explanations, translations & flashcards.";
        }

        return StudyCapabilitiesResponse.builder()
                .relatedPassagesAvailable(relatedOk || meiliOk)
                .aiTutorAvailable(tutorOk)
                .activeChatModel(activeChat)
                .availableChatModels(chatModels)
                .hintMessage(hint)
                .build();
    }

    /**
     * Surfaces semantically connected passages and personal notes from OTHER books in the user's
     * Maktabah library using the selected text's embedding vector.
     */
    public UnifiedSearchResponse findRelatedAcrossLibrary(RelatedPassagesRequest request) {
        long startNs = System.nanoTime();
        String rawText = request.getText() == null ? "" : request.getText().trim();
        if (rawText.isEmpty() || !appProperties.getSearch().isEnabled() || !schemaInitializer.ensureInitialized()) {
            return UnifiedSearchResponse.builder()
                    .query("")
                    .effectiveMode(SearchMode.LEXICAL)
                    .searchEnabled(appProperties.getSearch().isEnabled())
                    .meilisearchAvailable(false)
                    .hybridAvailable(false)
                    .processingTimeMs(0)
                    .books(List.of())
                    .passages(List.of())
                    .notes(List.of())
                    .build();
        }

        String clipped = rawText.length() > 900 ? rawText.substring(0, 900) : rawText;
        String displayQuery = ArabicSearchNormalizer.normalizeDisplay(clipped);
        BookLoreUser user = authenticationService.getAuthenticatedUser();
        int limit = Math.max(1, Math.min(request.getLimit(), 15));

        float[] vector = null;
        SearchMode mode = SearchMode.LEXICAL;
        if (appProperties.getSearch().isHybridEnabled()) {
            try {
                vector = ollamaEmbeddingClient.embedQuery(displayQuery);
                if (vector != null) {
                    mode = SearchMode.HYBRID;
                }
            } catch (Exception e) {
                log.debug("Semantic query vector unavailable for related-passages; falling back to keyword overlap: {}", e.getMessage());
            }
        }

        String basePassageFilter = securityFilterBuilder.buildCatalogOrPassageFilter(user, null, null, null);
        String baseNotesFilter = securityFilterBuilder.buildNotesFilter(user, null, null);
        if (request.getCurrentBookId() != null) {
            basePassageFilter = basePassageFilter.isBlank()
                    ? "bookId != " + request.getCurrentBookId()
                    : "(" + basePassageFilter + ") AND bookId != " + request.getCurrentBookId();
            baseNotesFilter = "(" + baseNotesFilter + ") AND bookId != " + request.getCurrentBookId();
        }

        String shortKeywordQuery = extractTopKeywords(displayQuery, 8);

        Map<String, Object> passageQuery = new LinkedHashMap<>();
        passageQuery.put("indexUid", MeilisearchSchemaInitializer.INDEX_PASSAGES);
        passageQuery.put("limit", limit + 4);
        passageQuery.put("filter", basePassageFilter);
        passageQuery.put("distinct", "bookId");
        passageQuery.put("attributesToHighlight", List.of("text"));
        passageQuery.put("attributesToCrop", List.of("text:38"));
        passageQuery.put("cropMarker", "…");
        passageQuery.put("highlightPreTag", SnippetHighlighterSanitizer.PRE_SENTINEL);
        passageQuery.put("highlightPostTag", SnippetHighlighterSanitizer.POST_SENTINEL);

        Map<String, Object> notesQuery = new LinkedHashMap<>();
        notesQuery.put("indexUid", MeilisearchSchemaInitializer.INDEX_NOTES);
        notesQuery.put("limit", Math.min(limit, 6) + 2);
        notesQuery.put("filter", baseNotesFilter);
        notesQuery.put("attributesToHighlight", List.of("note", "selectedText"));
        notesQuery.put("attributesToCrop", List.of("note:32", "selectedText:32"));
        notesQuery.put("cropMarker", "…");
        notesQuery.put("highlightPreTag", SnippetHighlighterSanitizer.PRE_SENTINEL);
        notesQuery.put("highlightPostTag", SnippetHighlighterSanitizer.POST_SENTINEL);

        if (mode == SearchMode.HYBRID && vector != null) {
            passageQuery.put("q", shortKeywordQuery);
            passageQuery.put("vector", vector);
            passageQuery.put("hybrid", Map.of(
                    "embedder", MeilisearchSchemaInitializer.EMBEDDER_NAME,
                    "semanticRatio", 0.82
            ));
            notesQuery.put("q", shortKeywordQuery);
            notesQuery.put("vector", vector);
            notesQuery.put("hybrid", Map.of(
                    "embedder", MeilisearchSchemaInitializer.EMBEDDER_NAME,
                    "semanticRatio", 0.82
            ));
        } else {
            passageQuery.put("q", shortKeywordQuery);
            notesQuery.put("q", shortKeywordQuery);
        }

        try {
            JsonNode root = meilisearchClient.multiSearch(List.of(passageQuery, notesQuery));
            JsonNode results = root.path("results");
            JsonNode pHits = results.size() > 0 ? results.get(0).path("hits") : null;
            JsonNode nHits = results.size() > 1 ? results.get(1).path("hits") : null;

            Set<Long> candidateBookIds = new LinkedHashSet<>();
            collectBookIds(pHits, candidateBookIds);
            collectBookIds(nHits, candidateBookIds);
            Set<Long> authorizedIds = securityFilterBuilder.filterAuthorizedBookIdsFromDatabase(candidateBookIds, user);

            List<UnifiedSearchResponse.PassageSearchHit> passages = new ArrayList<>();
            if (pHits != null && pHits.isArray()) {
                for (JsonNode h : pHits) {
                    if (passages.size() >= limit) break;
                    long bId = h.path("bookId").asLong(-1L);
                    if (!authorizedIds.contains(bId)) continue;
                    Long fileId = h.hasNonNull("bookFileId") ? h.get("bookFileId").asLong() : null;
                    String bType = h.path("bookType").asText("PDF");
                    Integer pageNum = h.hasNonNull("pageNumber") ? h.get("pageNumber").asInt() : null;
                    Integer spineIdx = h.hasNonNull("spineIndex") ? h.get("spineIndex").asInt() : null;
                    String spineHref = h.hasNonNull("spineHref") ? h.get("spineHref").asText() : null;
                    String formatted = h.path("_formatted").path("text").asText(h.path("text").asText(""));

                    passages.add(UnifiedSearchResponse.PassageSearchHit.builder()
                            .id(h.path("id").asText())
                            .bookId(bId)
                            .bookFileId(fileId)
                            .libraryId(h.path("libraryId").asLong())
                            .bookType(bType)
                            .primaryFormat(h.path("isPrimaryFormat").asBoolean(true))
                            .bookTitle(h.path("bookTitle").asText(""))
                            .coverUpdatedOn(h.hasNonNull("coverUpdatedOn") ? h.get("coverUpdatedOn").asText() : null)
                            .chapterTitle(h.hasNonNull("chapterTitle") ? h.get("chapterTitle").asText() : null)
                            .pageNumber(pageNum)
                            .spineIndex(spineIdx)
                            .spineHref(spineHref)
                            .highlightedSnippet(SnippetHighlighterSanitizer.toSafeHighlightedHtml(formatted))
                            .deepLink(UnifiedSearchService.buildPassageDeepLink(
                                    bId, fileId, bType, pageNum, spineIdx, spineHref, null))
                            .build());
                }
            }

            List<UnifiedSearchResponse.NoteSearchHit> notes = new ArrayList<>();
            if (nHits != null && nHits.isArray()) {
                for (JsonNode h : nHits) {
                    if (notes.size() >= limit) break;
                    long bId = h.path("bookId").asLong(-1L);
                    long ownerId = h.path("userId").asLong(-1L);
                    if (!Objects.equals(ownerId, user.getId()) || !authorizedIds.contains(bId)) continue;
                    String cfi = h.hasNonNull("cfi") ? h.get("cfi").asText() : null;
                    Integer pageNum = h.hasNonNull("pageNumber") ? h.get("pageNumber").asInt() : null;
                    Integer anchorPage = UnifiedSearchService.pdfPageFromAnchor(cfi);
                    String deepLink = anchorPage != null
                            ? "/pdf-reader/book/" + bId + "?page=" + anchorPage
                            : (cfi != null && !cfi.isBlank() ? "/ebook-reader/book/" + bId + "?cfi=" + cfi : "/book/" + bId);

                    notes.add(UnifiedSearchResponse.NoteSearchHit.builder()
                            .id(h.path("id").asText())
                            .sourceType(h.path("sourceType").asText(""))
                            .bookId(bId)
                            .libraryId(h.path("libraryId").asLong())
                            .bookTitle(h.path("bookTitle").asText(""))
                            .chapterTitle(h.hasNonNull("chapterTitle") ? h.get("chapterTitle").asText() : null)
                            .cfi(cfi)
                            .pageNumber(pageNum)
                            .color(h.hasNonNull("color") ? h.get("color").asText() : null)
                            .highlightedNote(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                                    h.path("_formatted").path("note").asText(h.path("note").asText(""))))
                            .highlightedSelectedText(SnippetHighlighterSanitizer.toSafeHighlightedHtml(
                                    h.path("_formatted").path("selectedText").asText(h.path("selectedText").asText(""))))
                            .deepLink(deepLink)
                            .build());
                }
            }

            return UnifiedSearchResponse.builder()
                    .query(shortKeywordQuery)
                    .effectiveMode(mode)
                    .searchEnabled(true)
                    .meilisearchAvailable(true)
                    .hybridAvailable(mode == SearchMode.HYBRID)
                    .processingTimeMs((System.nanoTime() - startNs) / 1_000_000L)
                    .books(List.of())
                    .passages(passages)
                    .notes(notes)
                    .build();
        } catch (Exception e) {
            log.warn("Related passages lookup failed: {}", e.getMessage());
            return UnifiedSearchResponse.builder()
                    .query(shortKeywordQuery)
                    .effectiveMode(mode)
                    .searchEnabled(true)
                    .meilisearchAvailable(false)
                    .hybridAvailable(false)
                    .processingTimeMs((System.nanoTime() - startNs) / 1_000_000L)
                    .books(List.of())
                    .passages(List.of())
                    .notes(List.of())
                    .build();
        }
    }

    @Transactional(readOnly = true)
    public StudyExplainResponse runStudyAction(StudyExplainRequest request) {
        long startNs = System.nanoTime();
        String passage = request.getSelectedText() == null ? "" : request.getSelectedText().trim();
        if (passage.isEmpty()) {
            throw new APIException("Selected passage text is required", HttpStatus.BAD_REQUEST);
        }
        if (passage.length() > 4000) {
            passage = passage.substring(0, 4000);
        }

        String model = ollamaChatClient.resolveActiveChatModel(request.getPreferredModel());
        if (model == null || model.isBlank()) {
            throw new APIException(
                    "No generative chat model is installed in Ollama yet. Run 'ollama pull qwen2.5:7b' (or set OLLAMA_CHAT_MODEL) to enable AI study actions.",
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }

        String bookTitle = null;
        String authors = null;
        if (request.getBookId() != null) {
            Optional<BookEntity> bookOpt = bookRepository.findAllWithMetadataByIds(Set.of(request.getBookId()))
                    .stream().findFirst();
            if (bookOpt.isPresent() && bookOpt.get().getMetadata() != null) {
                BookMetadataEntity m = bookOpt.get().getMetadata();
                bookTitle = m.getTitle();
                if (m.getAuthors() != null) {
                    authors = m.getAuthors().stream()
                            .map(AuthorEntity::getName)
                            .filter(Objects::nonNull)
                            .collect(Collectors.joining(", "));
                }
            }
        }

        StudyActionType action = request.getAction() != null ? request.getAction() : StudyActionType.EXPLAIN;
        try {
            String output = ollamaChatClient.generateStudyAid(
                    model, action, bookTitle, authors, request.getChapterTitle(), passage, request.getTargetLanguage());
            return StudyExplainResponse.builder()
                    .action(action)
                    .model(model)
                    .markdownContent(output)
                    .processingTimeMs((System.nanoTime() - startNs) / 1_000_000L)
                    .build();
        } catch (Exception e) {
            log.warn("Ollama study action {} failed: {}", action, e.getMessage());
            throw new APIException("Ollama study request failed: " + e.getMessage(), HttpStatus.BAD_GATEWAY);
        }
    }

    /**
     * Exports a book's complete highlights and margin notes into a clean Obsidian-compatible
     * Markdown study guide with YAML frontmatter and section grouping.
     */
    @Transactional(readOnly = true)
    public String exportBookStudyMarkdown(Long bookId) {
        Long userId = authenticationService.getAuthenticatedUser().getId();
        BookEntity book = bookRepository.findAllWithMetadataByIds(Set.of(bookId)).stream()
                .findFirst()
                .orElseThrow(() -> new APIException("Book not found", HttpStatus.NOT_FOUND));

        BookMetadataEntity m = book.getMetadata();
        String title = m != null && m.getTitle() != null ? m.getTitle() : "Book #" + bookId;
        String authors = (m != null && m.getAuthors() != null && !m.getAuthors().isEmpty())
                ? m.getAuthors().stream().map(AuthorEntity::getName).filter(Objects::nonNull).collect(Collectors.joining(", "))
                : "Unknown Author";

        List<AnnotationEntity> highlights = annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(bookId, userId);
        List<BookNoteV2Entity> notesV2 = bookNoteV2Repository.findByBookIdAndUserIdOrderByCreatedAtDesc(bookId, userId);
        List<BookNoteEntity> bookNotes = bookNoteRepository.findByBookIdAndUserIdOrderByUpdatedAtDesc(bookId, userId);

        StringBuilder md = new StringBuilder(4096);
        md.append("---\n");
        md.append("title: \"").append(escapeYaml(title)).append("\"\n");
        md.append("authors: \"").append(escapeYaml(authors)).append("\"\n");
        if (m != null && m.getSeriesName() != null) {
            md.append("series: \"").append(escapeYaml(m.getSeriesName())).append("\"\n");
        }
        if (m != null && m.getIsbn13() != null) {
            md.append("isbn13: \"").append(escapeYaml(m.getIsbn13())).append("\"\n");
        }
        md.append("source: \"Maktabah\"\n");
        md.append("book_id: ").append(bookId).append("\n");
        md.append("tags:\n  - maktabah/study-notes\n");
        md.append("---\n\n");

        md.append("# ").append(title).append("\n");
        md.append("*").append(authors).append("*\n\n");

        if (!bookNotes.isEmpty()) {
            md.append("## Book Reflections\n\n");
            for (BookNoteEntity bn : bookNotes) {
                if (bn.getTitle() != null && !bn.getTitle().isBlank()) {
                    md.append("### ").append(bn.getTitle().trim()).append("\n");
                }
                md.append(bn.getContent().trim()).append("\n\n");
            }
        }

        if (!notesV2.isEmpty()) {
            md.append("## Margin Notes & Study Cards (").append(notesV2.size()).append(")\n\n");
            List<BookNoteV2Entity> chronological = new ArrayList<>(notesV2);
            Collections.reverse(chronological);
            for (BookNoteV2Entity n : chronological) {
                String loc = formatLocationLabel(n.getChapterTitle(), n.getCfi());
                md.append("### ").append(loc).append("\n");
                if (n.getSelectedText() != null && !n.getSelectedText().isBlank()) {
                    md.append("> ").append(n.getSelectedText().trim().replace("\n", "\n> ")).append("\n\n");
                }
                md.append(n.getNoteContent().trim()).append("\n\n");
                if (n.getCreatedAt() != null) {
                    md.append("*Recorded ").append(DATE_FMT.format(n.getCreatedAt())).append("*\n\n");
                }
                md.append("---\n\n");
            }
        }

        if (!highlights.isEmpty()) {
            md.append("## Highlights (").append(highlights.size()).append(")\n\n");
            List<AnnotationEntity> chronological = new ArrayList<>(highlights);
            Collections.reverse(chronological);
            for (AnnotationEntity a : chronological) {
                String loc = formatLocationLabel(a.getChapterTitle(), a.getCfi());
                md.append("- **").append(loc).append(":** ");
                md.append("\"").append(a.getText().trim().replace("\n", " ")).append("\"");
                if (a.getNote() != null && !a.getNote().isBlank()) {
                    md.append("\n  - *Note:* ").append(a.getNote().trim());
                }
                md.append("\n");
            }
            md.append("\n");
        }

        if (bookNotes.isEmpty() && notesV2.isEmpty() && highlights.isEmpty()) {
            md.append("*No highlights or margin notes recorded yet.*\n");
        }

        return md.toString();
    }

    private static String formatLocationLabel(String chapterTitle, String cfi) {
        Integer page = UnifiedSearchService.pdfPageFromAnchor(cfi);
        if (page != null) {
            if (chapterTitle != null && !chapterTitle.isBlank() && !chapterTitle.equalsIgnoreCase("Page " + page)) {
                return chapterTitle + " (p. " + page + ")";
            }
            return "Page " + page;
        }
        if (chapterTitle != null && !chapterTitle.isBlank()) {
            return chapterTitle;
        }
        return "Passage";
    }

    private static String extractTopKeywords(String text, int maxWords) {
        String[] tokens = text.split("\\s+");
        List<String> picked = new ArrayList<>(maxWords);
        for (String tok : tokens) {
            String cleaned = tok.replaceAll("[.,;:!?؟،؛\"'()\\[\\]{}]", "").trim();
            if (cleaned.length() >= 3) {
                picked.add(cleaned);
                if (picked.size() >= maxWords) break;
            }
        }
        return String.join(" ", picked);
    }

    private static void collectBookIds(JsonNode hits, Set<Long> out) {
        if (hits == null || !hits.isArray()) return;
        for (JsonNode h : hits) {
            long id = h.path("bookId").asLong(-1L);
            if (id > 0) out.add(id);
        }
    }

    private static String escapeYaml(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}