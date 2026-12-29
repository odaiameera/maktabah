package org.booklore.service.study;

import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.search.UnifiedSearchResponse;
import org.booklore.model.dto.study.RelatedPassagesRequest;
import org.booklore.model.dto.study.StudyCapabilitiesResponse;
import org.booklore.model.entity.*;
import org.booklore.repository.AnnotationRepository;
import org.booklore.repository.BookNoteRepository;
import org.booklore.repository.BookNoteV2Repository;
import org.booklore.repository.BookRepository;
import org.booklore.service.restriction.ContentRestrictionService;
import org.booklore.service.search.client.MeilisearchClient;
import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.booklore.service.search.index.MeilisearchSchemaInitializer;
import org.booklore.service.search.security.SearchSecurityFilterBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StudyCompanionServiceTest {

    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private MeilisearchClient meilisearchClient;
    @Mock
    private MeilisearchSchemaInitializer schemaInitializer;
    @Mock
    private OllamaEmbeddingClient ollamaEmbeddingClient;
    @Mock
    private OllamaStudyChatClient ollamaChatClient;
    @Mock
    private ContentRestrictionService contentRestrictionService;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private AnnotationRepository annotationRepository;
    @Mock
    private BookNoteV2Repository bookNoteV2Repository;
    @Mock
    private BookNoteRepository bookNoteRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StudyCompanionService studyCompanionService;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getSearch().setEnabled(true);
        props.getSearch().setHybridEnabled(true);

        SearchSecurityFilterBuilder securityFilterBuilder =
                new SearchSecurityFilterBuilder(contentRestrictionService, bookRepository);

        studyCompanionService = new StudyCompanionService(
                props,
                authenticationService,
                meilisearchClient,
                schemaInitializer,
                ollamaEmbeddingClient,
                ollamaChatClient,
                securityFilterBuilder,
                bookRepository,
                annotationRepository,
                bookNoteV2Repository,
                bookNoteRepository
        );
    }

    @Test
    void pdfHighlightLinksKeepThePageButNotTheAnnotationId() {
        String link = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                org.booklore.service.search.UnifiedSearchService.class, "buildNoteDeepLink",
                42L, "ANNOTATION", "PDF", "pdf:page:118#1700000000", null, "book");
        assertThat(link).isEqualTo("/pdf-reader/book/42?page=118&highlight=book");
    }

    @Test
    void unavailableConfiguredChatModelDoesNotEnableTutor() {
        AppProperties props = new AppProperties();
        props.getSearch().setOllamaChatModel("missing");
        OllamaStudyChatClient client = new OllamaStudyChatClient(props, objectMapper) {
            @Override
            public List<String> discoverChatModels() {
                return List.of();
            }
        };
        assertThat(client.resolveActiveChatModel(null)).isNull();
    }

    @Test
    void filtersEmbeddingModelsOutOfChatModelDiscovery() {
        assertThat(OllamaStudyChatClient.isEmbeddingModel("nomic-embed-text-v2-moe:latest")).isTrue();
        assertThat(OllamaStudyChatClient.isEmbeddingModel("nomic-embed-text:latest")).isTrue();
        assertThat(OllamaStudyChatClient.isEmbeddingModel("bge-m3:latest")).isTrue();
        assertThat(OllamaStudyChatClient.isEmbeddingModel("qwen2.5:7b")).isFalse();
        assertThat(OllamaStudyChatClient.isEmbeddingModel("llama3.2:latest")).isFalse();
    }

    @Test
    void exportsCleanObsidianMarkdownWithPdfPageAndEpubChapterAnchors() {
        BookLoreUser user = BookLoreUser.builder().id(7L).build();
        when(authenticationService.getAuthenticatedUser()).thenReturn(user);

        AuthorEntity author = AuthorEntity.builder().name("ابن خلدون").build();
        BookMetadataEntity meta = BookMetadataEntity.builder()
                .title("المقدمة")
                .authors(List.of(author))
                .isbn13("9789953890000")
                .build();
        BookEntity book = BookEntity.builder()
                .id(42L)
                .metadata(meta)
                .build();

        when(bookRepository.findAllWithMetadataByIds(Set.of(42L))).thenReturn(List.of(book));
        when(bookNoteRepository.findByBookIdAndUserIdOrderByUpdatedAtDesc(42L, 7L)).thenReturn(List.of());
        when(bookNoteV2Repository.findByBookIdAndUserIdOrderByCreatedAtDesc(42L, 7L)).thenReturn(List.of(
                BookNoteV2Entity.builder()
                        .id(1L)
                        .cfi("pdf:page:118#ai-1700000000")
                        .selectedText("إن التاريخ في باطنه نظر وتحقيق")
                        .noteContent("تأسيس علم العمران البشري ونقد الروايات.")
                        .chapterTitle("Page 118")
                        .createdAt(LocalDateTime.of(2026, 12, 29, 10, 30))
                        .build()
        ));
        when(annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(42L, 7L)).thenReturn(List.of(
                AnnotationEntity.builder()
                        .id(2L)
                        .cfi("epubcfi(/6/8!/4/2)")
                        .text("العصبية والملك")
                        .chapterTitle("الفصل الثالث")
                        .build()
        ));

        String md = studyCompanionService.exportBookStudyMarkdown(42L);

        assertThat(md)
                .contains("title: \"المقدمة\"")
                .contains("authors: \"ابن خلدون\"")
                .contains("### Page 118")
                .doesNotContain("#ai-1700000000")
                .contains("> إن التاريخ في باطنه نظر وتحقيق")
                .contains("تأسيس علم العمران البشري ونقد الروايات.")
                .contains("**الفصل الثالث:** \"العصبية والملك\"");
    }

    @Test
    void findsRelatedPassagesAcrossOtherBooksWhileEnforcingLiveDbAuthorization() throws Exception {
        BookLoreUser.UserPermissions perms = new BookLoreUser.UserPermissions();
        perms.setAdmin(false);
        BookLoreUser user = BookLoreUser.builder()
                .id(7L)
                .permissions(perms)
                .assignedLibraries(List.of(Library.builder().id(1L).build()))
                .build();

        when(authenticationService.getAuthenticatedUser()).thenReturn(user);
        when(schemaInitializer.ensureInitialized()).thenReturn(true);
        when(ollamaEmbeddingClient.embedQuery(anyString())).thenReturn(new float[]{0.6f, 0.8f});
        when(contentRestrictionService.getUserRestrictions(7L)).thenReturn(List.of());

        String multiResp = """
                {
                  "results": [
                    {
                      "hits": [
                        {"id": "passage_88_3", "bookId": 55, "bookFileId": 88, "libraryId": 1, "bookType": "EPUB", "isPrimaryFormat": true, "bookTitle": "طبقات الأمم", "spineHref": "ch2.xhtml", "text": "تاريخ العلوم", "_formatted": {"text": "تاريخ [[__MKT_HL_OPEN__]]العلوم[[__MKT_HL_CLOSE__]]"}},
                        {"id": "passage_99_1", "bookId": 999, "bookFileId": 99, "libraryId": 5, "bookType": "PDF", "bookTitle": "Unauthorized Book", "pageNumber": 9, "text": "Secret"}
                      ]
                    },
                    { "hits": [] }
                  ]
                }
                """;
        when(meilisearchClient.multiSearch(anyList())).thenReturn(objectMapper.readTree(multiResp));

        BookEntity authorizedBook55 = BookEntity.builder()
                .id(55L)
                .deleted(false)
                .library(LibraryEntity.builder().id(1L).build())
                .build();
        BookEntity unauthorizedBook999 = BookEntity.builder()
                .id(999L)
                .deleted(false)
                .library(LibraryEntity.builder().id(5L).build())
                .build();

        when(bookRepository.findAllWithMetadataByIds(anySet()))
                .thenReturn(List.of(authorizedBook55, unauthorizedBook999));
        when(contentRestrictionService.applyRestrictions(anyList(), eq(7L)))
                .thenAnswer(inv -> inv.getArgument(0));

        UnifiedSearchResponse resp = studyCompanionService.findRelatedAcrossLibrary(
                RelatedPassagesRequest.builder().currentBookId(42L).text("في تاريخ العلوم والعمران").limit(5).build()
        );

        assertThat(resp.getPassages()).hasSize(1);
        assertThat(resp.getPassages().getFirst().getBookId()).isEqualTo(55L);
        assertThat(resp.getPassages().getFirst().getDeepLink()).contains("/ebook-reader/book/55?fileId=88");
        assertThat(resp.getPassages().getFirst().getHighlightedSnippet()).contains("<mark>العلوم</mark>");
    }

    @Test
    void reportsCapabilitiesWithHelpfulHintWhenNoChatModelPulledYet() {
        when(meilisearchClient.isHealthy()).thenReturn(true);
        when(ollamaEmbeddingClient.checkHealth()).thenReturn(
                new OllamaEmbeddingClient.OllamaHealth(true, true, "nomic-embed-text-v2-moe", "OK"));
        when(ollamaChatClient.discoverChatModels()).thenReturn(List.of());
        when(ollamaChatClient.resolveActiveChatModel(null)).thenReturn(null);

        StudyCapabilitiesResponse cap = studyCompanionService.getCapabilities();
        assertThat(cap.isRelatedPassagesAvailable()).isTrue();
        assertThat(cap.isAiTutorAvailable()).isFalse();
        assertThat(cap.getHintMessage()).contains("ollama pull");
    }
}