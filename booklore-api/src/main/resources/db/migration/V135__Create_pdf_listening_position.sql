-- Independent of visual position and EPUB playback. Never store book text or audio here.
CREATE TABLE pdf_listening_position (
    user_id BIGINT NOT NULL,
    book_file_id BIGINT NOT NULL,
    page_number INT NOT NULL,
    paragraph_index INT NOT NULL,
    part_index INT NOT NULL,
    fingerprint VARCHAR(16) NOT NULL,
    finished BOOLEAN NOT NULL,
    revision BIGINT NOT NULL,
    PRIMARY KEY (user_id, book_file_id),
    CONSTRAINT fk_pdf_listening_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_pdf_listening_file FOREIGN KEY (book_file_id) REFERENCES book_file(id) ON DELETE CASCADE
);
