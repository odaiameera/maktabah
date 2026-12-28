package org.booklore.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.Set;

@Repository
public class SearchNoteAccessRepository {

    public record NoteRef(String sourceType, long sourceEntityId, long bookId, Long sourceVersion) {
    }

    private final JdbcClient jdbc;

    public SearchNoteAccessRepository(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
    }

    // Check all candidates in one round trip without reading note text or large PDF annotation blobs.
    // Only the legacy book_notes table lacks an optimistic lock version.
    public Set<NoteRef> findOwnedNotes(Long userId, Set<Long> ids) {
        if (userId == null || ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("""
                SELECT 'EPUB_ANNOT', id, book_id, version FROM annotations WHERE user_id = :user AND id IN (:ids)
                UNION ALL
                SELECT 'NOTE_V2', id, book_id, version FROM book_notes_v2 WHERE user_id = :user AND id IN (:ids)
                UNION ALL
                SELECT 'PDF_ANNOT', id, book_id, version FROM pdf_annotations WHERE user_id = :user AND id IN (:ids)
                UNION ALL
                SELECT 'BOOK_NOTE', id, book_id, NULL FROM book_notes WHERE user_id = :user AND id IN (:ids)
                """)
                .param("user", userId)
                .param("ids", ids)
                .query((rs, row) -> new NoteRef(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getObject(4, Long.class)))
                .list());
    }
}
