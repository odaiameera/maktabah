package org.booklore.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PdfListeningRepositoryTest {
    private DriverManagerDataSource db;
    private JdbcTemplate sql;

    @BeforeEach
    void createSchema() {
        db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MariaDB;DB_CLOSE_DELAY=-1");
        sql = new JdbcTemplate(db);
        sql.execute("create table users(id bigint primary key)");
        sql.execute("create table book_file(id bigint primary key)");
        sql.update("insert into users values (1), (2)");
        sql.update("insert into book_file values (42), (43)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V135__Create_pdf_listening_position.sql")).execute(db);
    }

    @Test
    void restoresWithinOneUserAndFileAndRejectsLateWriters() {
        var repo = new PdfListeningRepository(db);
        var first = new PdfListeningRepository.Position(11, 0, 0, "123456ab", false, 0);
        assertTrue(repo.save(1, 42, first));
        assertFalse(repo.save(1, 42, first));
        assertTrue(repo.find(2, 42).isEmpty());
        assertTrue(repo.find(1, 43).isEmpty());
        var second = new PdfListeningRepository.Position(12, 1, 2, "abc12345", false, 1);
        assertTrue(repo.save(1, 42, second));
        assertFalse(repo.save(1, 42, second));
        assertEquals(new PdfListeningRepository.Position(12, 1, 2, "abc12345", false, 2),
                new PdfListeningRepository(db).find(1, 42).orElseThrow());
        assertTrue(repo.save(1, 42, new PdfListeningRepository.Position(14, 2, 0, "bbbbbbbb", true, 2)));
        assertTrue(repo.find(1, 42).orElseThrow().finished());
    }

    @Test
    void fileRemovalAlsoRemovesThePrivateCheckpoint() {
        sql.update("insert into pdf_listening_position (user_id,book_file_id,page_number,paragraph_index,part_index,fingerprint,revision,finished) values(1,42,12,2,0,'ff012abc',1,false)");
        sql.update("delete from book_file where id = 42");
        assertEquals(0, sql.queryForObject("select count(*) from pdf_listening_position", Integer.class));
    }
}
