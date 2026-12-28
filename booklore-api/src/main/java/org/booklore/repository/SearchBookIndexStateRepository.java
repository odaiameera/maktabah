package org.booklore.repository;

import org.booklore.model.entity.SearchBookIndexStateEntity;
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
public interface SearchBookIndexStateRepository extends JpaRepository<SearchBookIndexStateEntity, Long> {

    @Query("""
            SELECT s FROM SearchBookIndexStateEntity s
            WHERE (s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.PENDING
                   OR (s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.PROCESSING
                       AND s.leaseUntil IS NOT NULL AND s.leaseUntil < :now))
              AND (s.nextRetryAt IS NULL OR s.nextRetryAt <= :now)
            ORDER BY s.bookId ASC
            """)
    List<SearchBookIndexStateEntity> findClaimableLexical(@Param("now") LocalDateTime now, Pageable pageable);

    @Query("""
            SELECT s FROM SearchBookIndexStateEntity s
            WHERE s.lexicalStatus = org.booklore.model.enums.SearchLexicalStatus.READY
              AND (s.vectorStatus = org.booklore.model.enums.SearchVectorStatus.PENDING
                   OR (s.vectorStatus = org.booklore.model.enums.SearchVectorStatus.PROCESSING
                       AND s.leaseUntil IS NOT NULL AND s.leaseUntil < :now))
              AND (s.nextRetryAt IS NULL OR s.nextRetryAt <= :now)
            ORDER BY s.bookId ASC
            """)
    List<SearchBookIndexStateEntity> findClaimableVector(@Param("now") LocalDateTime now, Pageable pageable);

    long countByLexicalStatus(SearchLexicalStatus status);

    long countByVectorStatus(SearchVectorStatus status);

    @Modifying
    @Query("""
            UPDATE SearchBookIndexStateEntity s
            SET s.leaseUntil = :leaseUntil
            WHERE s.bookId = :bookId
            """)
    int extendLease(@Param("bookId") Long bookId, @Param("leaseUntil") LocalDateTime leaseUntil);
}
