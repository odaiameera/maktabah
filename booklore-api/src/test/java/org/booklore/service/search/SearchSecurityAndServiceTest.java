package org.booklore.service.search;

import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.ContentRestriction;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.search.SearchMode;
import org.booklore.model.dto.search.UnifiedSearchRequest;
import org.booklore.model.dto.search.UnifiedSearchResponse;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.ContentRestrictionMode;
import org.booklore.model.enums.ContentRestrictionType;
import org.booklore.repository.BookRepository;
import org.booklore.repository.SearchBookIndexStateRepository;
import org.booklore.repository.SearchFileIndexStateRepository;
import org.booklore.repository.SearchNoteAccessRepository;
import org.booklore.repository.SearchNoteAccessRepository.NoteRef;
import org.booklore.repository.SearchOutboxEventRepository;
import org.booklore.service.restriction.ContentRestrictionService;
import org.booklore.service.search.client.MeilisearchClient;
import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.booklore.service.search.index.MeilisearchSchemaInitializer;
import org.booklore.service.search.security.SearchSecurityFilterBuilder;
import org.booklore.service.search.text.SnippetHighlighterSanitizer;
import org.booklore.service.search.worker.SearchIndexingWorker;
import org.booklore.service.search.worker.SearchOutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchSecurityAndServiceTest {

    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private MeilisearchClient meilisearchClient;
    @Mock
    private MeilisearchSchemaInitializer schemaInitializer;
    @Mock
    private OllamaEmbeddingClient ollamaClient;
    @Mock
    private ContentRestrictionService contentRestrictionService;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private SearchOutboxService outboxService;
    @Mock
    private SearchIndexingWorker indexingWorker;
    @Mock
    private SearchBookIndexStateRepository bookStateRepository;
    @Mock
    private SearchFileIndexStateRepository fileStateRepository;
    @Mock
    private SearchOutboxEventRepository outboxRepository;
    @Mock
    private SearchNoteAccessRepository noteAccessRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SearchSecurityFilterBuilder securityFilterBuilder;
    private UnifiedSearchService unifiedSearchService;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getSearch().setEnabled(true);
        props.getSearch().setHybridEnabled(true);

        securityFilterBuilder = new SearchSecurityFilterBuilder(contentRestrictionService, bookRepository);
        unifiedSearchService = new UnifiedSearchService(
                props,
                authenticationService,
                meilisearchClient,
                schemaInitializer,
                ollamaClient,
                securityFilterBuilder,
                outboxService,
                indexingWorker,
                bookStateRepository,
                fileStateRepository,
                outboxRepository,
                noteAccessRepository
        );
    }

    @Test
    void enforcesStrictUserIdAndContentRestrictionsInCompiledFilters() {
        BookLoreUser.UserPermissions perms = new BookLoreUser.UserPermissions();
        perms.setAdmin(false);
        BookLoreUser user = BookLoreUser.builder()
                .id(42L)
                .permissions(perms)
                .assignedLibraries(List.of(Library.builder().id(3L).build(), Library.builder().id(7L).build()))
                .build();

        when(contentRestrictionService.getUserRestrictions(42L)).thenReturn(List.of(
                ContentRestriction.builder()
                        .restrictionType(ContentRestrictionType.TAG)
                        .mode(ContentRestrictionMode.EXCLUDE)
                        .value("Horror")
                        .build(),
                ContentRestriction.builder()
                        .restrictionType(ContentRestrictionType.AGE_RATING)
                        .mode(ContentRestrictionMode.EXCLUDE)
                        .value("18")
                        .build()
        ));

        String passageFilter = securityFilterBuilder.buildCatalogOrPassageFilter(user, null, null, null);
        String notesFilter = securityFilterBuilder.buildNotesFilter(user, null, null);

        assertThat(passageFilter)
                .contains("libraryId IN [")
                .contains("NOT tagsLower IN [\"horror\"]")
                .contains("(hasAgeRating = false OR ageRating < 18)");
        assertThat(notesFilter).startsWith("userId = 42 AND (");
    }

    @Test
    void stripsStaleRevokedBooksAndOtherUsersNotesViaLiveDatabasePostValidation() throws Exception {
        BookLoreUser.UserPermissions perms = new BookLoreUser.UserPermissions();
        perms.setAdmin(false);
        BookLoreUser userA = BookLoreUser.builder()
                .id(10L)
                .permissions(perms)
                .assignedLibraries(List.of(Library.builder().id(1L).build()))
                .build();

        when(authenticationService.getAuthenticatedUser()).thenReturn(userA);
        when(schemaInitializer.ensureInitialized()).thenReturn(true);
        when(contentRestrictionService.getUserRestrictions(10L)).thenReturn(List.of());

        // Simulate Meilisearch returning:
        // - Book 100 (valid, in library 1)
        // - Book 200 (stale index hit: soft-deleted in MariaDB!)
        // - Book 300 (stale index hit: moved to library 99 which userA cannot access!)
        // - Note 1 owned by userA (userId=10) on Book 100
        // - Note 2 owned by userB (userId=999) on Book 100 — MUST NEVER LEAK!
        String mockMultiResponse = """
                {
                  "results": [
                    {
                      "hits": [
                        {"id": "book_100", "bookId": 100, "libraryId": 1, "title": "المقدمة", "authors": ["ابن خلدون"], "_formatted": {"title": "[[__MKT_HL_OPEN__]]المقدمة[[__MKT_HL_CLOSE__]]"}},
                        {"id": "book_200", "bookId": 200, "libraryId": 1, "title": "Deleted Book", "authors": []},
                        {"id": "book_300", "bookId": 300, "libraryId": 99, "title": "Secret Library Book", "authors": []}
                      ]
                    },
                    {
                      "hits": [
                        {"id": "passage_555_0", "bookId": 100, "bookFileId": 555, "libraryId": 1, "bookType": "PDF", "isPrimaryFormat": false, "bookTitle": "المقدمة", "pageNumber": 84, "text": "العمران البشري", "_formatted": {"text": "[[__MKT_HL_OPEN__]]العمران[[__MKT_HL_CLOSE__]] <script>evil()</script> البشري"}},
                        {"id": "passage_999_0", "bookId": 300, "bookFileId": 999, "libraryId": 99, "bookType": "PDF", "bookTitle": "Secret", "pageNumber": 1, "text": "Secret"}
                      ]
                    },
                    {
                      "hits": [
                        {"id": "note_NOTE_V2_1", "sourceType": "NOTE_V2", "sourceEntityId": 1, "sourceVersion": 3, "userId": 10, "bookId": 100, "libraryId": 1, "bookTitle": "المقدمة", "cfi": "epubcfi(/6/4!/4/2)", "note": "My private note"},
                        {"id": "note_NOTE_V2_3", "sourceType": "NOTE_V2", "sourceEntityId": 3, "sourceVersion": 1, "userId": 10, "bookId": 100, "note": "Deleted in MariaDB"},
                        {"id": "note_BOOK_NOTE_1", "sourceType": "BOOK_NOTE", "sourceEntityId": 1, "userId": 10, "bookId": 100, "note": "Same ID but another owner's legacy note"},
                        {"id": "note_PDF_ANNOT_4_0", "sourceType": "PDF_ANNOT", "sourceEntityId": 4, "sourceVersion": 0, "userId": 10, "bookId": 100, "note": "Removed from a newer PDF annotation revision"},
                        {"id": "note_EPUB_ANNOT_5", "sourceType": "EPUB_ANNOT", "sourceEntityId": 5, "sourceVersion": 1, "userId": 10, "bookId": 100, "note": "Moved to another book"},
                        {"id": "note_NOTE_V2_2", "sourceType": "NOTE_V2", "sourceEntityId": 2, "userId": 999, "bookId": 100, "libraryId": 1, "bookTitle": "المقدمة", "cfi": "epubcfi(/6/8!/4/2)", "note": "Other user's secret note"}
                      ]
                    }
                  ]
                }
                """;
        JsonNode parsedMulti = objectMapper.readTree(mockMultiResponse);
        when(meilisearchClient.multiSearch(anyList())).thenReturn(parsedMulti);

        BookEntity book100 = BookEntity.builder()
                .id(100L)
                .deleted(false)
                .library(LibraryEntity.builder().id(1L).build())
                .metadata(BookMetadataEntity.builder().title("المقدمة").build())
                .build();
        BookEntity book200Deleted = BookEntity.builder()
                .id(200L)
                .deleted(true)
                .library(LibraryEntity.builder().id(1L).build())
                .build();
        BookEntity book300WrongLib = BookEntity.builder()
                .id(300L)
                .deleted(false)
                .library(LibraryEntity.builder().id(99L).build())
                .build();

        when(bookRepository.findAllWithMetadataByIds(anySet()))
                .thenReturn(List.of(book100, book200Deleted, book300WrongLib));
        when(contentRestrictionService.applyRestrictions(anyList(), eq(10L)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(noteAccessRepository.findOwnedNotes(10L, Set.of(1L, 3L, 4L, 5L))).thenReturn(Set.of(
                new NoteRef("NOTE_V2", 1, 100, 3L),
                new NoteRef("PDF_ANNOT", 4, 100, 1L),
                new NoteRef("EPUB_ANNOT", 5, 300, 1L)
        ));

        UnifiedSearchResponse resp = unifiedSearchService.search(UnifiedSearchRequest.builder()
                .query("العمران")
                .mode(SearchMode.LEXICAL)
                .build());

        // Stale deleted book (200) and unauthorized library book (300) stripped!
        assertThat(resp.getBooks()).extracting(UnifiedSearchResponse.BookSearchHit::getBookId)
                .containsExactly(100L);
        assertThat(resp.getPassages()).hasSize(1);

        // Deep-link includes explicit fileId=555 + bookType=PDF + page=84!
        UnifiedSearchResponse.PassageSearchHit passage = resp.getPassages().getFirst();
        assertThat(passage.getBookFileId()).isEqualTo(555L);
        assertThat(passage.getDeepLink()).contains("/pdf-reader/book/100?fileId=555&bookType=PDF&page=84");

        // XSS <script> escaped while <mark> preserved!
        assertThat(passage.getHighlightedSnippet())
                .contains("<mark>العمران</mark>")
                .contains("&lt;script&gt;evil()&lt;/script&gt;")
                .doesNotContain("<script>");

        // Zero cross-user note leakage: userId=999 stripped!
        assertThat(resp.getNotes()).hasSize(1);
        assertThat(resp.getNotes().getFirst().getHighlightedNote()).isEqualTo("My private note");
    }

    @Test
    void sanitizesHtmlWhilePreservingMarkTags() {
        String raw = "<img src=x onerror=alert(1)> "
                + SnippetHighlighterSanitizer.PRE_SENTINEL + "مكتبة" + SnippetHighlighterSanitizer.POST_SENTINEL;
        assertThat(SnippetHighlighterSanitizer.toSafeHighlightedHtml(raw))
                .isEqualTo("&lt;img src=x onerror=alert(1)&gt; <mark>مكتبة</mark>");
    }
}
