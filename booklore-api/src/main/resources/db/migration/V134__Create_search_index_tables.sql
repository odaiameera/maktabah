CREATE TABLE IF NOT EXISTS search_outbox_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id VARCHAR(128) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    payload_json TEXT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME NULL,
    lease_until DATETIME NULL,
    last_error TEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_search_outbox_claim (status, next_retry_at, lease_until, id),
    INDEX idx_search_outbox_aggregate (aggregate_type, aggregate_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS search_book_index_state (
    book_id BIGINT PRIMARY KEY,
    metadata_updated_at DATETIME NULL,
    pipeline_version INT NOT NULL DEFAULT 1,
    lexical_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    vector_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    embedder_model VARCHAR(128) NULL,
    vector_dimensions INT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME NULL,
    lease_until DATETIME NULL,
    last_error TEXT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_search_book_state_book FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE CASCADE,
    INDEX idx_search_book_lexical_claim (lexical_status, next_retry_at, lease_until),
    INDEX idx_search_book_vector_claim (vector_status, next_retry_at, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS search_file_index_state (
    book_file_id BIGINT PRIMARY KEY,
    book_id BIGINT NOT NULL,
    content_hash VARCHAR(128) NULL,
    pipeline_version INT NOT NULL DEFAULT 1,
    lexical_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    vector_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    chunk_count INT NOT NULL DEFAULT 0,
    embedder_model VARCHAR(128) NULL,
    vector_dimensions INT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME NULL,
    lease_until DATETIME NULL,
    last_error TEXT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_search_file_state_file FOREIGN KEY (book_file_id) REFERENCES book_file (id) ON DELETE CASCADE,
    CONSTRAINT fk_search_file_state_book FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE CASCADE,
    INDEX idx_search_file_lexical_claim (lexical_status, next_retry_at, lease_until),
    INDEX idx_search_file_vector_claim (vector_status, next_retry_at, lease_until),
    INDEX idx_search_file_book (book_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
