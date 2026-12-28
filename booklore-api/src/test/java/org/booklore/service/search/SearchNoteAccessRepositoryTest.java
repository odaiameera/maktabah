package org.booklore.service.search;

import org.booklore.repository.SearchNoteAccessRepository;
import org.booklore.repository.SearchNoteAccessRepository.NoteRef;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SearchNoteAccessRepositoryTest {
    @Test
    void onlyReturnsCurrentRowsOwnedByTheRequesterAcrossAllNoteSources() {
        try (var db = new SingleConnectionDataSource("jdbc:h2:mem:;MODE=MariaDB", true)) {
            var jdbc = new JdbcTemplate(db);
            var repository = new SearchNoteAccessRepository(db);
            for (String table : List.of("annotations", "book_notes_v2", "pdf_annotations")) {
                jdbc.execute("CREATE TABLE " + table + " (id BIGINT, user_id BIGINT, book_id BIGINT, version BIGINT)");
                jdbc.update("INSERT INTO " + table + " VALUES (1, 42, 100, 3), (2, 99, 100, 0), (3, 42, 100, 1)");
            }
            jdbc.execute("CREATE TABLE book_notes (id BIGINT, user_id BIGINT, book_id BIGINT)");
            jdbc.update("INSERT INTO book_notes VALUES (1, 99, 100), (2, 42, 101)");
            jdbc.update("DELETE FROM annotations WHERE id = 1");

            assertThat(repository.findOwnedNotes(42L, Set.of(1L, 2L))).containsExactlyInAnyOrder(
                    new NoteRef("NOTE_V2", 1, 100, 3L),
                    new NoteRef("PDF_ANNOT", 1, 100, 3L),
                    new NoteRef("BOOK_NOTE", 2, 101, null)
            );
            assertThat(repository.findOwnedNotes(42L, Set.of())).isEmpty();
        }
    }
}
