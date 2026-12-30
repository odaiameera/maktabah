package org.booklore.repository;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.Optional;

@Repository
public class PdfListeningRepository {
    public record Position(@Min(1) int page, @Min(0) int paragraph, @Min(0) int part,
                           @NotNull @Pattern(regexp = "[0-9a-f]{8}") String fingerprint,
                           boolean finished, @Min(0) @Max(9007199254740990L) long revision) {}

    private final JdbcClient jdbc;

    public PdfListeningRepository(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Position> find(long user, long file) {
        return jdbc.sql("""
                SELECT page_number, paragraph_index, part_index, fingerprint, finished, revision
                FROM pdf_listening_position WHERE user_id = ? AND book_file_id = ?
                """).params(user, file)
                .query((rs, row) -> new Position(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                        rs.getString(4), rs.getBoolean(5), rs.getLong(6))).optional();
    }

    // Compare and advance in a single statement. An old tab cannot roll back a newer bookmark.
    public boolean save(long user, long file, Position p) {
        if (p.revision() == 0) {
            try {
                return jdbc.sql("""
                        INSERT INTO pdf_listening_position
                        (user_id, book_file_id, page_number, paragraph_index, part_index, fingerprint, finished, revision)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                        """).params(user, file, p.page(), p.paragraph(), p.part(), p.fingerprint(), p.finished()).update() == 1;
            } catch (DuplicateKeyException ignored) {
                return false;
            }
        }
        return jdbc.sql("""
                UPDATE pdf_listening_position
                SET page_number = ?, paragraph_index = ?, part_index = ?, fingerprint = ?, finished = ?, revision = revision + 1
                WHERE user_id = ? AND book_file_id = ? AND revision = ?
                """).params(p.page(), p.paragraph(), p.part(), p.fingerprint(), p.finished(), user, file, p.revision()).update() == 1;
    }
}
