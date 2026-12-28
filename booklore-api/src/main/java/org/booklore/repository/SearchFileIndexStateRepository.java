package org.booklore.repository;

import org.booklore.model.entity.SearchFileIndexStateEntity;
import org.booklore.model.enums.SearchLexicalStatus;
import org.booklore.model.enums.SearchVectorStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface SearchFileIndexStateRepository extends JpaRepository<SearchFileIndexStateEntity, Long> {

    @Query("""
            SELECT s FROM SearchFileIndexStateEntity s
            WHERE (s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.PENDING
                   OR (s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.PROCESSING
                       AND s.leaseUntil IS NOT NULL AND s.leaseUntil < :now))
              AND (s.nextRetryAt IS NULL OR s.nextRetryAt <= :now)
            ORDER BY s.bookFileId ASC
            """)
    List<SearchFileIndexStateEntity> findClaimableLexical(@Param("now") LocalDateTime now, Pageable pageable);

    @Query("""
            SELECT s FROM SearchFileIndexStateEntity s
            WHERE s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.READY
              AND (s.vectorStatus = org.booklore.model.enums.SearchVectorStatus.PENDING
                   OR (s.vectorStatus = org.booklore.model.enums.SearchVectorStatus.PROCESSING
                       AND s.leaseUntil IS NOT NULL AND s.leaseUntil < :now))
              AND (s.nextRetryAt IS NULL OR s.nextRetryAt <= :now)
            ORDER BY s.bookFileId ASC
            """)
    List<SearchFileIndexStateEntity> findClaimableVector(@Param("now") LocalDateTime now, Pageable pageable);

    List<SearchFileIndexStateEntity> findByBookId(Long bookId);

    long countByLexicalStatus(SearchLexicalStatus status);

    long countByVectorStatus(SearchVectorStatus status);

    @Modifying
    @Query("""
            UPDATE SearchFileIndexStateEntity s
            SET s.leaseUntil = :leaseUntil
            WHERE s.bookFileId = :bookFileId
            """)
    int extendLease(@Param("bookFileId") Long bookFileId, @Param("leaseUntil") LocalDateTime leaseUntil);
}
