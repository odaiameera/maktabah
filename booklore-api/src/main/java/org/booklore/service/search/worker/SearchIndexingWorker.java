package org.booklore.service.search.worker;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.model.entity.*;
import org.booklore.model.enums.*;
import org.booklore.repository.*;
import org.booklore.service.search.client.MeilisearchClient;
import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.booklore.service.search.extractor.EpubPassageExtractor;
import org.booklore.service.search.extractor.PdfPassageExtractor;
import org.booklore.service.search.index.MeilisearchSchemaInitializer;
import org.booklore.service.search.index.SearchDocumentMapper;
import org.booklore.service.search.text.PassageChunk;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Two-stage background indexing worker using Java 25 Virtual Threads:
 * <ul>
 *   <li><b>Stage A (Fast Lexical Lane)</b>: Drains {@code search_outbox_event} (notes &amp; delete tombstones),
 *       indexes book catalog docs, and extracts PDF/EPUB passages into Meilisearch—awaiting Meilisearch's
 *       async task completion ({@code waitForTask}) before marking MariaDB {@code READY} / {@code DONE}.</li>
 *   <li><b>Stage B (Single-Concurrency Ollama Vector Lane)</b>: Enriches books and passages with
 *       {@code nomic-embed-text-v2-moe} float32 embeddings in throttled batches while renewing
 *       {@code lease_until} heartbeats after every batch.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchIndexingWorker {

    private static final int MAX_ATTEMPTS = 5;
    private static final Duration LEASE_DURATION = Duration.ofMinutes(3);
    private static final Duration MEILI_TASK_TIMEOUT = Duration.ofSeconds(60);
    private static final int MEILI_PASSAGE_UPLOAD_BATCH = 200;

    private final AppProperties appProperties;
    private final MeilisearchSchemaInitializer schemaInitializer;
    private final MeilisearchClient meilisearchClient;
    private final OllamaEmbeddingClient ollamaClient;
    private final SearchDocumentMapper documentMapper;
    private final PdfPassageExtractor pdfExtractor;
    private final EpubPassageExtractor epubExtractor;
    private final SearchOutboxService outboxService;
    private final SearchOutboxEventRepository outboxRepository;
    private final SearchBookIndexStateRepository bookStateRepository;
    private final SearchFileIndexStateRepository fileStateRepository;
    private final BookRepository bookRepository;
    private final BookFileRepository bookFileRepository;
    private final AnnotationRepository annotationRepository;
    private final BookNoteV2Repository bookNoteV2Repository;
    private final BookNoteRepository bookNoteRepository;
    private final PdfAnnotationRepository pdfAnnotationRepository;
    private final TransactionTemplate transactionTemplate;

    private ScheduledExecutorService scheduler;
    private ExecutorService virtualExecutor;
    private final AtomicBoolean lexicalRunning = new AtomicBoolean(false);
    private final AtomicBoolean vectorRunning = new AtomicBoolean(false);
    private volatile boolean shuttingDown = false;

    @PostConstruct
    public void init() {
        this.virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("maktabah-search-sched").factory());
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown = true;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (virtualExecutor != null) {
            virtualExecutor.shutdownNow();
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        AppProperties.Search cfg = appProperties.getSearch();
        if (!cfg.isEnabled() || !cfg.isWorkerEnabled()) {
            log.info("Maktabah search background worker disabled (enabled={}, workerEnabled={})",
                    cfg.isEnabled(), cfg.isWorkerEnabled());
            return;
        }

        scheduler.schedule(() -> {
            try {
                outboxService.reconcileLibraryState(false);
            } catch (Exception e) {
                log.warn("Initial search state reconciliation failed: {}", e.getMessage());
            }
            triggerWorkersAsync();
        }, 5, TimeUnit.SECONDS);

        scheduler.scheduleWithFixedDelay(this::triggerWorkersAsync, 15, 15, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                outboxService.reconcileLibraryState(false);
            } catch (Exception e) {
                log.debug("Periodic search reconciliation skipped: {}", e.getMessage());
            }
        }, 5, 5, TimeUnit.MINUTES);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWakeSignal(SearchOutboxService.SearchWakeSignal signal) {
        if (appProperties.getSearch().isEnabled() && appProperties.getSearch().isWorkerEnabled()) {
            triggerWorkersAsync();
        }
    }

    public void triggerWorkersAsync() {
        if (shuttingDown || !appProperties.getSearch().isEnabled()) {
            return;
        }
        if (lexicalRunning.compareAndSet(false, true)) {
            virtualExecutor.submit(() -> {
                try {
                    runLexicalDrainLoop();
                } finally {
                    lexicalRunning.set(false);
                }
            });
        }
        if (appProperties.getSearch().isHybridEnabled() && vectorRunning.compareAndSet(false, true)) {
            virtualExecutor.submit(() -> {
                try {
                    runVectorDrainLoop();
                } finally {
                    vectorRunning.set(false);
                }
            });
        }
    }

    /**
     * Synchronous drain cycle exposed for deterministic integration testing and Milestone 0 benchmarks.
     */
    public void processPendingSynchronously() {
        runLexicalDrainLoop();
        if (appProperties.getSearch().isHybridEnabled()) {
            runVectorDrainLoop();
        }
    }

    private void runLexicalDrainLoop() {
        if (!schemaInitializer.ensureInitialized()) {
            return;
        }
        boolean didWork;
        do {
            didWork = false;
            if (shuttingDown) return;
            didWork |= processOutboxBatch();
            if (shuttingDown) return;
            didWork |= processBookLexicalBatch();
            if (shuttingDown) return;
            didWork |= processFileLexicalBatch();
        } while (didWork && !shuttingDown);
    }

    private void runVectorDrainLoop() {
        if (!schemaInitializer.ensureInitialized()) {
            return;
        }
        OllamaEmbeddingClient.OllamaHealth health = ollamaClient.checkHealth();
        if (!health.reachable() || !health.modelInstalled()) {
            log.debug("Skipping Ollama vector pass: {}", health.message());
            return;
        }

        boolean didWork;
        do {
            didWork = false;
            if (shuttingDown) return;
            didWork |= processBookVectorBatch();
            if (shuttingDown) return;
            didWork |= processFileVectorOne();
        } while (didWork && !shuttingDown);
    }

    private boolean processOutboxBatch() {
        List<SearchOutboxEventEntity> claimed = claimOutboxEvents(25);
        if (claimed.isEmpty()) {
            return false;
        }
        for (SearchOutboxEventEntity event : claimed) {
            if (shuttingDown) break;
            try {
                executeOutboxEvent(event);
                markOutboxDone(event.getId());
            } catch (Exception e) {
                log.warn("Search outbox event {} ({} {}) failed: {}",
                        event.getId(), event.getOperation(), event.getAggregateType(), e.getMessage());
                markOutboxFailedOrRetry(event.getId(), e.getMessage());
            }
        }
        return true;
    }

    private void executeOutboxEvent(SearchOutboxEventEntity event) throws Exception {
        SearchAggregateType type = event.getAggregateType();
        String aggId = event.getAggregateId();

        if (event.getOperation() == SearchOutboxOperation.DELETE) {
            long taskUid = switch (type) {
                case BOOK -> {
                    long t1 = meilisearchClient.deleteDocument(MeilisearchSchemaInitializer.INDEX_BOOKS,
                            SearchDocumentMapper.bookDocId(Long.parseLong(aggId)));
                    long t2 = meilisearchClient.deleteDocumentsByFilter(MeilisearchSchemaInitializer.INDEX_PASSAGES,
                            "bookId = " + Long.parseLong(aggId));
                    long t3 = meilisearchClient.deleteDocumentsByFilter(MeilisearchSchemaInitializer.INDEX_NOTES,
                            "bookId = " + Long.parseLong(aggId));
                    meilisearchClient.waitForTask(t1, MEILI_TASK_TIMEOUT);
                    meilisearchClient.waitForTask(t2, MEILI_TASK_TIMEOUT);
                    yield t3;
                }
                case BOOK_FILE -> meilisearchClient.deleteDocumentsByFilter(
                        MeilisearchSchemaInitializer.INDEX_PASSAGES, "bookFileId = " + Long.parseLong(aggId));
                case PDF_ANNOT -> {
                    // aggId can be numeric entityId or "bookId:userId" composite when deleted via deleteByBookIdAndUserId
                    if (aggId.contains(":")) {
                        String[] parts = aggId.split(":");
                        yield meilisearchClient.deleteDocumentsByFilter(MeilisearchSchemaInitializer.INDEX_NOTES,
                                "sourceType = 'PDF_ANNOT' AND bookId = " + Long.parseLong(parts[0])
                                        + " AND userId = " + Long.parseLong(parts[1]));
                    } else {
                        yield meilisearchClient.deleteDocumentsByFilter(MeilisearchSchemaInitializer.INDEX_NOTES,
                                "sourceType = 'PDF_ANNOT' AND sourceEntityId = " + Long.parseLong(aggId));
                    }
                }
                case EPUB_ANNOT, NOTE_V2, BOOK_NOTE -> meilisearchClient.deleteDocument(
                        MeilisearchSchemaInitializer.INDEX_NOTES, SearchDocumentMapper.noteDocId(type, aggId));
            };
            meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
            return;
        }

        // UPSERT for Notes/Annotations
        Long entityId = Long.parseLong(aggId);
        List<Map<String, Object>> noteDocs = transactionTemplate.execute(status -> buildNoteDocsForUpsert(type, entityId));
        if (type == SearchAggregateType.PDF_ANNOT) {
            long delTask = meilisearchClient.deleteDocumentsByFilter(MeilisearchSchemaInitializer.INDEX_NOTES,
                    "sourceType = 'PDF_ANNOT' AND sourceEntityId = " + entityId);
            meilisearchClient.waitForTask(delTask, MEILI_TASK_TIMEOUT);
        }
        if (noteDocs == null || noteDocs.isEmpty()) {
            if (type != SearchAggregateType.PDF_ANNOT) {
                long delTask = meilisearchClient.deleteDocument(MeilisearchSchemaInitializer.INDEX_NOTES,
                        SearchDocumentMapper.noteDocId(type, aggId));
                meilisearchClient.waitForTask(delTask, MEILI_TASK_TIMEOUT);
            }
            return;
        }

        // Best-effort inline embedding for single notes if Ollama is healthy so notes immediately support semantic search
        if (appProperties.getSearch().isHybridEnabled()) {
            try {
                List<String> texts = noteDocs.stream()
                        .map(d -> {
                            String note = Objects.toString(d.get("note"), "");
                            String sel = Objects.toString(d.get("selectedText"), "");
                            return (note + " " + sel).trim();
                        })
                        .toList();
                List<float[]> vectors = ollamaClient.embedDocuments(texts);
                for (int i = 0; i < noteDocs.size() && i < vectors.size(); i++) {
                    noteDocs.get(i).put("_vectors", Map.of(MeilisearchSchemaInitializer.EMBEDDER_NAME, vectors.get(i)));
                }
            } catch (Exception e) {
                log.debug("Ollama unavailable during note upsert; indexing note lexically first: {}", e.getMessage());
            }
        }

        long taskUid = meilisearchClient.replaceDocuments(MeilisearchSchemaInitializer.INDEX_NOTES, noteDocs);
        meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
    }

    private List<Map<String, Object>> buildNoteDocsForUpsert(SearchAggregateType type, Long entityId) {
        return switch (type) {
            case EPUB_ANNOT -> annotationRepository.findById(entityId)
                    .filter(a -> a.getBook() != null && !Boolean.TRUE.equals(a.getBook().getDeleted()))
                    .map(a -> List.of(documentMapper.toEpubAnnotationNoteDoc(a)))
                    .orElse(List.of());
            case NOTE_V2 -> bookNoteV2Repository.findById(entityId)
                    .filter(n -> n.getBook() != null && !Boolean.TRUE.equals(n.getBook().getDeleted()))
                    .map(n -> List.of(documentMapper.toBookNoteV2Doc(n)))
                    .orElse(List.of());
            case BOOK_NOTE -> bookNoteRepository.findById(entityId)
                    .filter(n -> n.getBook() != null && !Boolean.TRUE.equals(n.getBook().getDeleted()))
                    .map(n -> List.of(documentMapper.toLegacyBookNoteDoc(n)))
                    .orElse(List.of());
            case PDF_ANNOT -> pdfAnnotationRepository.findById(entityId)
                    .filter(p -> p.getBook() != null && !Boolean.TRUE.equals(p.getBook().getDeleted()))
                    .map(documentMapper::toPdfAnnotationDocs)
                    .orElse(List.of());
            default -> List.of();
        };
    }

    private boolean processBookLexicalBatch() {
        List<Long> bookIds = claimBookLexicalIds(25);
        if (bookIds.isEmpty()) {
            return false;
        }

        List<Map<String, Object>> batchDocs = new ArrayList<>(bookIds.size());
        List<Long> indexedIds = new ArrayList<>(bookIds.size());

        transactionTemplate.executeWithoutResult(status -> {
            List<BookEntity> books = bookRepository.findAllWithMetadataByIds(new LinkedHashSet<>(bookIds));
            Map<Long, BookEntity> byId = new HashMap<>();
            for (BookEntity b : books) {
                byId.put(b.getId(), b);
            }
            for (Long bookId : bookIds) {
                BookEntity b = byId.get(bookId);
                if (b != null && !Boolean.TRUE.equals(b.getDeleted())) {
                    batchDocs.add(documentMapper.toBookDocument(b));
                    indexedIds.add(bookId);
                }
            }
        });

        try {
            if (!batchDocs.isEmpty()) {
                long taskUid = meilisearchClient.replaceDocuments(MeilisearchSchemaInitializer.INDEX_BOOKS, batchDocs);
                meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
            }
            markBooksLexicalReady(bookIds);
        } catch (Exception e) {
            log.warn("Failed indexing book catalog lexical batch ({} books): {}", bookIds.size(), e.getMessage());
            markBooksFailedOrRetry(bookIds, e.getMessage(), true);
        }
        return true;
    }

    private boolean processFileLexicalBatch() {
        List<Long> fileIds = claimFileLexicalIds(3);
        if (fileIds.isEmpty()) {
            return false;
        }

        AppProperties.Search cfg = appProperties.getSearch();
        for (Long fileId : fileIds) {
            if (shuttingDown) break;
            try {
                FileExtractionTarget target = transactionTemplate.execute(status -> loadFileExtractionTarget(fileId));
                if (target == null) {
                    markFileStatus(fileId, SearchLexicalStatus.SKIPPED_UNSUPPORTED, SearchVectorStatus.SKIPPED, 0, null);
                    continue;
                }
                if (!Files.exists(target.filePath())) {
                    throw new java.io.FileNotFoundException("Book file not found on disk: " + target.filePath());
                }

                Runnable heartbeat = () -> renewFileLease(fileId);
                List<PassageChunk> chunks;
                boolean scannedPdf = false;

                if (target.bookType() == BookFileType.PDF) {
                    PdfPassageExtractor.ExtractionResult res = pdfExtractor.extract(
                            target.filePath(), cfg.getChunkMaxTokens(), cfg.getChunkOverlapTokens(), heartbeat);
                    chunks = res.chunks();
                    scannedPdf = res.scannedPdf();
                } else if (target.bookType() == BookFileType.EPUB) {
                    chunks = epubExtractor.extract(
                            target.filePath(), cfg.getChunkMaxTokens(), cfg.getChunkOverlapTokens(), heartbeat);
                } else {
                    markFileStatus(fileId, SearchLexicalStatus.SKIPPED_UNSUPPORTED, SearchVectorStatus.SKIPPED, 0, null);
                    continue;
                }

                // Clear stale chunks for this bookFileId before uploading fresh chunks
                long delTask = meilisearchClient.deleteDocumentsByFilter(
                        MeilisearchSchemaInitializer.INDEX_PASSAGES, "bookFileId = " + fileId);
                meilisearchClient.waitForTask(delTask, MEILI_TASK_TIMEOUT);

                if (scannedPdf) {
                    markFileStatus(fileId, SearchLexicalStatus.SKIPPED_SCANNED_PDF, SearchVectorStatus.SKIPPED, 0, null);
                    continue;
                }

                if (chunks.isEmpty()) {
                    markFileStatus(fileId, SearchLexicalStatus.READY, SearchVectorStatus.SKIPPED, 0, null);
                    continue;
                }

                List<Map<String, Object>> docs = transactionTemplate.execute(status -> {
                    BookFileEntity bf = bookFileRepository.findById(fileId).orElseThrow();
                    BookEntity book = bookRepository.findAllWithMetadataByIds(Set.of(bf.getBook().getId()))
                            .stream().findFirst().orElse(bf.getBook());
                    List<Map<String, Object>> mapped = new ArrayList<>(chunks.size());
                    for (PassageChunk chunk : chunks) {
                        mapped.add(documentMapper.toPassageDocument(book, bf, chunk));
                    }
                    return mapped;
                });

                if (docs != null) {
                    for (int i = 0; i < docs.size(); i += MEILI_PASSAGE_UPLOAD_BATCH) {
                        int end = Math.min(docs.size(), i + MEILI_PASSAGE_UPLOAD_BATCH);
                        long taskUid = meilisearchClient.replaceDocuments(
                                MeilisearchSchemaInitializer.INDEX_PASSAGES, docs.subList(i, end));
                        meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
                        renewFileLease(fileId);
                    }
                }

                SearchVectorStatus nextVec = cfg.isHybridEnabled() ? SearchVectorStatus.PENDING : SearchVectorStatus.DISABLED;
                markFileStatus(fileId, SearchLexicalStatus.READY, nextVec, chunks.size(), null);
                log.info("Indexed {} lexical passages for bookFileId={} ({})", chunks.size(), fileId, target.filePath().getFileName());
            } catch (Exception e) {
                log.warn("Failed extracting/indexing passages for bookFileId={}: {}", fileId, e.getMessage());
                markFileFailedOrRetry(fileId, e.getMessage(), true);
            }
        }
        return true;
    }

    private boolean processBookVectorBatch() {
        int batchSize = Math.max(1, Math.min(32, appProperties.getSearch().getOllamaBatchSize()));
        List<Long> bookIds = claimBookVectorIds(batchSize);
        if (bookIds.isEmpty()) {
            return false;
        }

        try {
            List<String> docIds = new ArrayList<>(bookIds.size());
            List<String> prompts = new ArrayList<>(bookIds.size());

            transactionTemplate.executeWithoutResult(status -> {
                List<BookEntity> books = bookRepository.findAllWithMetadataByIds(new LinkedHashSet<>(bookIds));
                for (BookEntity b : books) {
                    if (!Boolean.TRUE.equals(b.getDeleted())) {
                        String prompt = documentMapper.buildBookEmbeddingPrompt(b);
                        if (!prompt.isBlank()) {
                            docIds.add(SearchDocumentMapper.bookDocId(b.getId()));
                            prompts.add(prompt);
                        }
                    }
                }
            });

            if (!prompts.isEmpty()) {
                List<float[]> vectors = ollamaClient.embedDocuments(prompts);
                List<Map<String, Object>> patches = new ArrayList<>(docIds.size());
                for (int i = 0; i < docIds.size() && i < vectors.size(); i++) {
                    patches.add(Map.of(
                            "id", docIds.get(i),
                            "_vectors", Map.of(MeilisearchSchemaInitializer.EMBEDDER_NAME, vectors.get(i))
                    ));
                }
                long taskUid = meilisearchClient.patchDocuments(MeilisearchSchemaInitializer.INDEX_BOOKS, patches);
                meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
            }

            markBooksVectorReady(bookIds);
        } catch (Exception e) {
            log.warn("Failed embedding book catalog batch ({} books): {}", bookIds.size(), e.getMessage());
            markBooksFailedOrRetry(bookIds, e.getMessage(), false);
        }
        return true;
    }

    private boolean processFileVectorOne() {
        List<Long> claimed = claimFileVectorIds(1);
        if (claimed.isEmpty()) {
            return false;
        }
        Long fileId = claimed.getFirst();
        int batchSize = Math.max(4, Math.min(48, appProperties.getSearch().getOllamaBatchSize()));

        try {
            int offset = 0;
            int pageLimit = batchSize * 4;
            while (!shuttingDown) {
                JsonNode results = meilisearchClient.fetchDocuments(
                        MeilisearchSchemaInitializer.INDEX_PASSAGES,
                        "bookFileId = " + fileId,
                        List.of("id", "bookTitle", "chapterTitle", "text"),
                        pageLimit,
                        offset
                );
                if (results == null || !results.isArray() || results.isEmpty()) {
                    break;
                }

                List<String> ids = new ArrayList<>(results.size());
                List<String> prompts = new ArrayList<>(results.size());
                for (JsonNode doc : results) {
                    String id = doc.path("id").asText(null);
                    String text = doc.path("text").asText("");
                    if (id != null && !text.isBlank()) {
                        ids.add(id);
                        prompts.add(documentMapper.buildPassageEmbeddingPrompt(
                                doc.path("bookTitle").asText(null),
                                doc.path("chapterTitle").asText(null),
                                text
                        ));
                    }
                }

                for (int i = 0; i < prompts.size() && !shuttingDown; i += batchSize) {
                    int end = Math.min(prompts.size(), i + batchSize);
                    List<float[]> vectors = ollamaClient.embedDocuments(prompts.subList(i, end));
                    List<Map<String, Object>> patches = new ArrayList<>(vectors.size());
                    for (int j = 0; j < vectors.size(); j++) {
                        patches.add(Map.of(
                                "id", ids.get(i + j),
                                "_vectors", Map.of(MeilisearchSchemaInitializer.EMBEDDER_NAME, vectors.get(j))
                        ));
                    }
                    long taskUid = meilisearchClient.patchDocuments(MeilisearchSchemaInitializer.INDEX_PASSAGES, patches);
                    meilisearchClient.waitForTask(taskUid, MEILI_TASK_TIMEOUT);
                    renewFileLease(fileId);
                }

                if (results.size() < pageLimit) {
                    break;
                }
                offset += results.size();
            }

            markFileVectorReady(fileId);
        } catch (Exception e) {
            log.warn("Failed embedding passages for bookFileId={}: {}", fileId, e.getMessage());
            markFileFailedOrRetry(fileId, e.getMessage(), false);
        }
        return true;
    }

    private FileExtractionTarget loadFileExtractionTarget(Long fileId) {
        return bookFileRepository.findById(fileId)
                .filter(BookFileEntity::isBookFormat)
                .filter(bf -> SearchOutboxService.isExtractableType(bf.getBookType()))
                .filter(bf -> bf.getBook() != null && !Boolean.TRUE.equals(bf.getBook().getDeleted()))
                .map(bf -> new FileExtractionTarget(bf.getBook().getId(), bf.getId(), bf.getBookType(), bf.getFullFilePath()))
                .orElse(null);
    }

    private List<SearchOutboxEventEntity> claimOutboxEvents(int limit) {
        return transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime lease = now.plus(LEASE_DURATION);
            List<SearchOutboxEventEntity> list = outboxRepository.findClaimable(now, PageRequest.of(0, limit));
            for (SearchOutboxEventEntity e : list) {
                e.setStatus(SearchOutboxStatus.PROCESSING);
                e.setLeaseUntil(lease);
            }
            return outboxRepository.saveAll(list);
        });
    }

    private List<Long> claimBookLexicalIds(int limit) {
        return transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime lease = now.plus(LEASE_DURATION);
            List<SearchBookIndexStateEntity> list = bookStateRepository.findClaimableLexical(now, PageRequest.of(0, limit));
            for (SearchBookIndexStateEntity s : list) {
                s.setLexicalStatus(SearchLexicalStatus.PROCESSING);
                s.setLeaseUntil(lease);
            }
            bookStateRepository.saveAll(list);
            return list.stream().map(SearchBookIndexStateEntity::getBookId).toList();
        });
    }

    private List<Long> claimBookVectorIds(int limit) {
        return transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime lease = now.plus(LEASE_DURATION);
            List<SearchBookIndexStateEntity> list = bookStateRepository.findClaimableVector(now, PageRequest.of(0, limit));
            for (SearchBookIndexStateEntity s : list) {
                s.setVectorStatus(SearchVectorStatus.PROCESSING);
                s.setLeaseUntil(lease);
            }
            bookStateRepository.saveAll(list);
            return list.stream().map(SearchBookIndexStateEntity::getBookId).toList();
        });
    }

    private List<Long> claimFileLexicalIds(int limit) {
        return transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime lease = now.plus(LEASE_DURATION);
            List<SearchFileIndexStateEntity> list = fileStateRepository.findClaimableLexical(now, PageRequest.of(0, limit));
            for (SearchFileIndexStateEntity s : list) {
                s.setLexicalStatus(SearchLexicalStatus.PROCESSING);
                s.setLeaseUntil(lease);
            }
            fileStateRepository.saveAll(list);
            return list.stream().map(SearchFileIndexStateEntity::getBookFileId).toList();
        });
    }

    private List<Long> claimFileVectorIds(int limit) {
        return transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime lease = now.plus(LEASE_DURATION);
            List<SearchFileIndexStateEntity> list = fileStateRepository.findClaimableVector(now, PageRequest.of(0, limit));
            for (SearchFileIndexStateEntity s : list) {
                s.setVectorStatus(SearchVectorStatus.PROCESSING);
                s.setLeaseUntil(lease);
            }
            fileStateRepository.saveAll(list);
            return list.stream().map(SearchFileIndexStateEntity::getBookFileId).toList();
        });
    }

    private void renewFileLease(Long fileId) {
        transactionTemplate.executeWithoutResult(status ->
                fileStateRepository.extendLease(fileId, LocalDateTime.now().plus(LEASE_DURATION)));
    }

    private void markOutboxDone(Long id) {
        transactionTemplate.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(e -> {
            e.setStatus(SearchOutboxStatus.DONE);
            e.setLeaseUntil(null);
            e.setLastError(null);
            outboxRepository.save(e);
        }));
    }

    private void markOutboxFailedOrRetry(Long id, String error) {
        transactionTemplate.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(e -> {
            int attempts = e.getAttemptCount() + 1;
            e.setAttemptCount(attempts);
            e.setLeaseUntil(null);
            e.setLastError(truncateError(error));
            if (attempts >= MAX_ATTEMPTS) {
                e.setStatus(SearchOutboxStatus.FAILED);
            } else {
                e.setStatus(SearchOutboxStatus.PENDING);
                e.setNextRetryAt(computeBackoff(attempts));
            }
            outboxRepository.save(e);
        }));
    }

    private void markBooksLexicalReady(List<Long> bookIds) {
        SearchVectorStatus nextVec = appProperties.getSearch().isHybridEnabled()
                ? SearchVectorStatus.PENDING
                : SearchVectorStatus.DISABLED;
        transactionTemplate.executeWithoutResult(status -> {
            List<SearchBookIndexStateEntity> states = bookStateRepository.findAllById(bookIds);
            for (SearchBookIndexStateEntity s : states) {
                s.setLexicalStatus(SearchLexicalStatus.READY);
                if (s.getVectorStatus() != SearchVectorStatus.READY) {
                    s.setVectorStatus(nextVec);
                }
                s.setAttemptCount(0);
                s.setNextRetryAt(null);
                s.setLeaseUntil(null);
                s.setLastError(null);
            }
            bookStateRepository.saveAll(states);
        });
    }

    private void markBooksVectorReady(List<Long> bookIds) {
        AppProperties.Search cfg = appProperties.getSearch();
        transactionTemplate.executeWithoutResult(status -> {
            List<SearchBookIndexStateEntity> states = bookStateRepository.findAllById(bookIds);
            for (SearchBookIndexStateEntity s : states) {
                s.setVectorStatus(SearchVectorStatus.READY);
                s.setEmbedderModel(cfg.getOllamaModel());
                s.setVectorDimensions(cfg.getVectorDimensions());
                s.setAttemptCount(0);
                s.setNextRetryAt(null);
                s.setLeaseUntil(null);
                s.setLastError(null);
            }
            bookStateRepository.saveAll(states);
        });
    }

    private void markBooksFailedOrRetry(List<Long> bookIds, String error, boolean lexicalPhase) {
        transactionTemplate.executeWithoutResult(status -> {
            List<SearchBookIndexStateEntity> states = bookStateRepository.findAllById(bookIds);
            for (SearchBookIndexStateEntity s : states) {
                int attempts = s.getAttemptCount() + 1;
                s.setAttemptCount(attempts);
                s.setLeaseUntil(null);
                s.setLastError(truncateError(error));
                if (attempts >= MAX_ATTEMPTS) {
                    if (lexicalPhase) s.setLexicalStatus(SearchLexicalStatus.FAILED);
                    else s.setVectorStatus(SearchVectorStatus.FAILED);
                } else {
                    if (lexicalPhase) s.setLexicalStatus(SearchLexicalStatus.PENDING);
                    else s.setVectorStatus(SearchVectorStatus.PENDING);
                    s.setNextRetryAt(computeBackoff(attempts));
                }
            }
            bookStateRepository.saveAll(states);
        });
    }

    private void markFileStatus(Long fileId, SearchLexicalStatus lexStatus, SearchVectorStatus vecStatus, int chunkCount, String err) {
        transactionTemplate.executeWithoutResult(status -> fileStateRepository.findById(fileId).ifPresent(s -> {
            s.setLexicalStatus(lexStatus);
            s.setVectorStatus(vecStatus);
            s.setChunkCount(chunkCount);
            s.setAttemptCount(0);
            s.setNextRetryAt(null);
            s.setLeaseUntil(null);
            s.setLastError(truncateError(err));
            fileStateRepository.save(s);
        }));
    }

    private void markFileVectorReady(Long fileId) {
        AppProperties.Search cfg = appProperties.getSearch();
        transactionTemplate.executeWithoutResult(status -> fileStateRepository.findById(fileId).ifPresent(s -> {
            s.setVectorStatus(SearchVectorStatus.READY);
            s.setEmbedderModel(cfg.getOllamaModel());
            s.setVectorDimensions(cfg.getVectorDimensions());
            s.setAttemptCount(0);
            s.setNextRetryAt(null);
            s.setLeaseUntil(null);
            s.setLastError(null);
            fileStateRepository.save(s);
        }));
    }

    private void markFileFailedOrRetry(Long fileId, String error, boolean lexicalPhase) {
        transactionTemplate.executeWithoutResult(status -> fileStateRepository.findById(fileId).ifPresent(s -> {
            int attempts = s.getAttemptCount() + 1;
            s.setAttemptCount(attempts);
            s.setLeaseUntil(null);
            s.setLastError(truncateError(error));
            if (attempts >= MAX_ATTEMPTS) {
                if (lexicalPhase) s.setLexicalStatus(SearchLexicalStatus.FAILED);
                else s.setVectorStatus(SearchVectorStatus.FAILED);
            } else {
                if (lexicalPhase) s.setLexicalStatus(SearchLexicalStatus.PENDING);
                else s.setVectorStatus(SearchVectorStatus.PENDING);
                s.setNextRetryAt(computeBackoff(attempts));
            }
            fileStateRepository.save(s);
        }));
    }

    private static LocalDateTime computeBackoff(int attempts) {
        long seconds = Math.min(900L, 15L * (1L << Math.min(attempts, 6)));
        return LocalDateTime.now().plusSeconds(seconds);
    }

    private static String truncateError(String err) {
        if (err == null) return null;
        return err.length() > 1500 ? err.substring(0, 1500) : err;
    }

    private record FileExtractionTarget(Long bookId, Long bookFileId, BookFileType bookType, Path filePath) {
    }
}
