package org.booklore.service.search.worker;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.model.entity.*;
import org.booklore.model.enums.*;
import org.booklore.repository.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Durable MariaDB outbox and state coordinator for Maktabah search indexing.
 * Writes state mutations inside the caller's database transaction and publishes a post-commit nudge
 * so workers wake immediately without relying solely on volatile in-memory events.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchOutboxService {

    public record SearchWakeSignal() {
    }

    private final AppProperties appProperties;
    private final SearchOutboxEventRepository outboxRepository;
    private final SearchBookIndexStateRepository bookStateRepository;
    private final SearchFileIndexStateRepository fileStateRepository;
    private final BookRepository bookRepository;
    private final BookFileRepository bookFileRepository;
    private final AnnotationRepository annotationRepository;
    private final BookNoteV2Repository bookNoteV2Repository;
    private final BookNoteRepository bookNoteRepository;
    private final PdfAnnotationRepository pdfAnnotationRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public void enqueueBookUpsert(Long bookId) {
        if (bookId == null || !appProperties.getSearch().isEnabled()) {
            return;
        }
        bookRepository.findById(bookId).ifPresent(book -> {
            if (Boolean.TRUE.equals(book.getDeleted())) {
                List<Long> fileIds = book.getBookFiles() == null ? List.of()
                        : book.getBookFiles().stream().map(BookFileEntity::getId).filter(Objects::nonNull).toList();
                enqueueBookDelete(bookId, fileIds);
                return;
            }
            upsertBookAndFilesState(book, false);
            eventPublisher.publishEvent(new SearchWakeSignal());
        });
    }

    @Transactional
    public void enqueueBookDelete(Long bookId, List<Long> bookFileIds) {
        if (bookId == null) {
            return;
        }
        outboxRepository.save(SearchOutboxEventEntity.builder()
                .aggregateType(SearchAggregateType.BOOK)
                .aggregateId(String.valueOf(bookId))
                .operation(SearchOutboxOperation.DELETE)
                .status(SearchOutboxStatus.PENDING)
                .build());

        if (bookFileIds != null) {
            for (Long fileId : bookFileIds) {
                if (fileId != null) {
                    outboxRepository.save(SearchOutboxEventEntity.builder()
                            .aggregateType(SearchAggregateType.BOOK_FILE)
                            .aggregateId(String.valueOf(fileId))
                            .operation(SearchOutboxOperation.DELETE)
                            .status(SearchOutboxStatus.PENDING)
                            .build());
                }
            }
        }
        eventPublisher.publishEvent(new SearchWakeSignal());
    }

    @Transactional
    public void enqueueNoteUpsert(SearchAggregateType type, Long entityId) {
        if (entityId == null || !appProperties.getSearch().isEnabled()) {
            return;
        }
        outboxRepository.save(SearchOutboxEventEntity.builder()
                .aggregateType(type)
                .aggregateId(String.valueOf(entityId))
                .operation(SearchOutboxOperation.UPSERT)
                .status(SearchOutboxStatus.PENDING)
                .build());
        eventPublisher.publishEvent(new SearchWakeSignal());
    }

    @Transactional
    public void enqueueNoteDelete(SearchAggregateType type, String aggregateId) {
        if (aggregateId == null) {
            return;
        }
        outboxRepository.save(SearchOutboxEventEntity.builder()
                .aggregateType(type)
                .aggregateId(aggregateId)
                .operation(SearchOutboxOperation.DELETE)
                .status(SearchOutboxStatus.PENDING)
                .build());
        eventPublisher.publishEvent(new SearchWakeSignal());
    }

    /**
     * Reconciles MariaDB source-of-truth entities against search state tables, queueing missing,
     * hash-changed, or pipeline-upgraded books, files, and notes.
     */
    @Transactional
    public int reconcileLibraryState(boolean forceFullReindex) {
        AppProperties.Search cfg = appProperties.getSearch();
        if (!cfg.isEnabled()) {
            return 0;
        }

        int queued = 0;
        Map<Long, SearchBookIndexStateEntity> existingBookStates = bookStateRepository.findAll().stream()
                .collect(Collectors.toMap(SearchBookIndexStateEntity::getBookId, Function.identity()));
        Map<Long, SearchFileIndexStateEntity> existingFileStates = fileStateRepository.findAll().stream()
                .collect(Collectors.toMap(SearchFileIndexStateEntity::getBookFileId, Function.identity()));

        List<BookEntity> allBooks = bookRepository.findAll();
        for (BookEntity book : allBooks) {
            if (Boolean.TRUE.equals(book.getDeleted())) {
                if (existingBookStates.containsKey(book.getId())) {
                    List<Long> fIds = book.getBookFiles() == null ? List.of()
                            : book.getBookFiles().stream().map(BookFileEntity::getId).toList();
                    enqueueBookDelete(book.getId(), fIds);
                    bookStateRepository.deleteById(book.getId());
                    queued++;
                }
                continue;
            }
            queued += reconcileSingleBook(book, existingBookStates.get(book.getId()), existingFileStates, forceFullReindex);
        }

        if (forceFullReindex || outboxRepository.count() == 0 && existingBookStates.isEmpty()) {
            for (AnnotationEntity a : annotationRepository.findAll()) {
                enqueueOutboxNoWake(SearchAggregateType.EPUB_ANNOT, String.valueOf(a.getId()), SearchOutboxOperation.UPSERT);
                queued++;
            }
            for (BookNoteV2Entity n : bookNoteV2Repository.findAll()) {
                enqueueOutboxNoWake(SearchAggregateType.NOTE_V2, String.valueOf(n.getId()), SearchOutboxOperation.UPSERT);
                queued++;
            }
            for (BookNoteEntity bn : bookNoteRepository.findAll()) {
                enqueueOutboxNoWake(SearchAggregateType.BOOK_NOTE, String.valueOf(bn.getId()), SearchOutboxOperation.UPSERT);
                queued++;
            }
            for (PdfAnnotationEntity pa : pdfAnnotationRepository.findAll()) {
                enqueueOutboxNoWake(SearchAggregateType.PDF_ANNOT, String.valueOf(pa.getId()), SearchOutboxOperation.UPSERT);
                queued++;
            }
        }

        // Purge completed outbox logs older than 7 days to keep MariaDB lean
        outboxRepository.deleteCompletedBefore(LocalDateTime.now().minusDays(7));

        if (queued > 0) {
            log.info("Search reconciliation queued {} items (forceFullReindex={})", queued, forceFullReindex);
            eventPublisher.publishEvent(new SearchWakeSignal());
        }
        return queued;
    }

    private void upsertBookAndFilesState(BookEntity book, boolean force) {
        Map<Long, SearchFileIndexStateEntity> fileMap = fileStateRepository.findByBookId(book.getId()).stream()
                .collect(Collectors.toMap(SearchFileIndexStateEntity::getBookFileId, Function.identity()));
        SearchBookIndexStateEntity bookState = bookStateRepository.findById(book.getId()).orElse(null);
        reconcileSingleBook(book, bookState, fileMap, force);
    }

    private int reconcileSingleBook(
            BookEntity book,
            SearchBookIndexStateEntity bookState,
            Map<Long, SearchFileIndexStateEntity> existingFileStates,
            boolean force
    ) {
        AppProperties.Search cfg = appProperties.getSearch();
        int targetVersion = cfg.getPipelineVersion();
        int targetDims = cfg.getVectorDimensions();
        String targetModel = cfg.getOllamaModel();
        SearchVectorStatus initialVecStatus = cfg.isHybridEnabled() ? SearchVectorStatus.PENDING : SearchVectorStatus.DISABLED;
        LocalDateTime metaUpdated = book.getMetadataUpdatedAt() != null
                ? LocalDateTime.ofInstant(book.getMetadataUpdatedAt(), ZoneOffset.UTC)
                : null;

        int changes = 0;
        boolean bookNeedsLexical = force
                || bookState == null
                || bookState.getPipelineVersion() != targetVersion
                || !Objects.equals(bookState.getMetadataUpdatedAt(), metaUpdated);
        boolean bookNeedsVector = cfg.isHybridEnabled() && (bookNeedsLexical
                || !Objects.equals(bookState.getEmbedderModel(), targetModel)
                || !Objects.equals(bookState.getVectorDimensions(), targetDims));

        if (bookNeedsLexical || bookNeedsVector) {
            SearchBookIndexStateEntity updated = bookState != null ? bookState : SearchBookIndexStateEntity.builder()
                    .bookId(book.getId())
                    .build();
            updated.setMetadataUpdatedAt(metaUpdated);
            updated.setPipelineVersion(targetVersion);
            if (bookNeedsLexical) {
                updated.setLexicalStatus(SearchLexicalStatus.PENDING);
            }
            updated.setVectorStatus(initialVecStatus);
            updated.setAttemptCount(0);
            updated.setNextRetryAt(null);
            updated.setLeaseUntil(null);
            updated.setLastError(null);
            bookStateRepository.save(updated);
            changes++;
        }

        if (book.getBookFiles() != null) {
            for (BookFileEntity bf : book.getBookFiles()) {
                if (bf.getId() == null || !bf.isBookFormat() || !isExtractableType(bf.getBookType())) {
                    continue;
                }
                SearchFileIndexStateEntity fs = existingFileStates.get(bf.getId());
                boolean fileNeedsLexical = force
                        || fs == null
                        || fs.getPipelineVersion() != targetVersion
                        || !Objects.equals(fs.getContentHash(), bf.getCurrentHash());
                boolean fileNeedsVector = cfg.isHybridEnabled() && (fileNeedsLexical
                        || !Objects.equals(fs.getEmbedderModel(), targetModel)
                        || !Objects.equals(fs.getVectorDimensions(), targetDims));

                if (fileNeedsLexical || fileNeedsVector) {
                    SearchFileIndexStateEntity updatedFs = fs != null ? fs : SearchFileIndexStateEntity.builder()
                            .bookFileId(bf.getId())
                            .bookId(book.getId())
                            .build();
                    updatedFs.setBookId(book.getId());
                    updatedFs.setContentHash(bf.getCurrentHash());
                    updatedFs.setPipelineVersion(targetVersion);
                    if (fileNeedsLexical) {
                        updatedFs.setLexicalStatus(SearchLexicalStatus.PENDING);
                    }
                    updatedFs.setVectorStatus(initialVecStatus);
                    updatedFs.setAttemptCount(0);
                    updatedFs.setNextRetryAt(null);
                    updatedFs.setLeaseUntil(null);
                    updatedFs.setLastError(null);
                    fileStateRepository.save(updatedFs);
                    changes++;
                }
            }
        }
        return changes;
    }

    private void enqueueOutboxNoWake(SearchAggregateType type, String aggregateId, SearchOutboxOperation op) {
        outboxRepository.save(SearchOutboxEventEntity.builder()
                .aggregateType(type)
                .aggregateId(aggregateId)
                .operation(op)
                .status(SearchOutboxStatus.PENDING)
                .build());
    }

    public static boolean isExtractableType(BookFileType type) {
        return type == BookFileType.PDF || type == BookFileType.EPUB;
    }
}
