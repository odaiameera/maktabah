package org.booklore.model.entity;

import jakarta.persistence.*;
import lombok.*;
import org.booklore.model.enums.SearchLexicalStatus;
import org.booklore.model.enums.SearchVectorStatus;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "search_file_index_state")
public class SearchFileIndexStateEntity {

    @Id
    @Column(name = "book_file_id")
    private Long bookFileId;

    @Column(name = "book_id", nullable = false)
    private Long bookId;

    @Column(name = "content_hash", length = 128)
    private String contentHash;

    @Column(name = "pipeline_version", nullable = false)
    @Builder.Default
    private int pipelineVersion = 1;

    @Enumerated(EnumType.STRING)
    @Column(name = "lexical_status", nullable = false, length = 32)
    @Builder.Default
    private SearchLexicalStatus lexicalStatus = SearchLexicalStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "vector_status", nullable = false, length = 32)
    @Builder.Default
    private SearchVectorStatus vectorStatus = SearchVectorStatus.PENDING;

    @Column(name = "chunk_count", nullable = false)
    @Builder.Default
    private int chunkCount = 0;

    @Column(name = "embedder_model", length = 128)
    private String embedderModel;

    @Column(name = "vector_dimensions")
    private Integer vectorDimensions;

    @Column(name = "attempt_count", nullable = false)
    @Builder.Default
    private int attemptCount = 0;

    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    @Column(name = "lease_until")
    private LocalDateTime leaseUntil;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
