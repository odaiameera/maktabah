package org.booklore.repository;

import org.booklore.model.entity.SearchOutboxEventEntity;
import org.booklore.model.enums.SearchOutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface SearchOutboxEventRepository extends JpaRepository<SearchOutboxEventEntity, Long> {

    @Query("""
            SELECT e FROM SearchOutboxEventEntity e
            WHERE (e.status = org.booklore.model.enums.SearchOutboxStatus.PENDING
                   OR (e.status = org.booklore.model.enums.SearchOutboxStatus.PROCESSING
                       AND e.leaseUntil IS NOT NULL AND e.leaseUntil < :now))
              AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now)
            ORDER BY e.id ASC
            """)
    List<SearchOutboxEventEntity> findClaimable(@Param("now") LocalDateTime now, Pageable pageable);

    long countByStatus(SearchOutboxStatus status);

    @Modifying
    @Query("DELETE FROM SearchOutboxEventEntity e WHERE e.status = org.booklore.model.enums.SearchOutboxStatus.DONE AND e.updatedAt < :cutoff")
    int deleteCompletedBefore(@Param("cutoff") LocalDateTime cutoff);
}
