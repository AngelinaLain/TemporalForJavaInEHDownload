CREATE TABLE pixiv_illustration_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    batch_id CHAR(36) NOT NULL,
    repair BOOLEAN NOT NULL,
    book_key VARCHAR(140) NOT NULL,
    title TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    images INT NOT NULL DEFAULT 0,
    missing INT NOT NULL DEFAULT 0,
    chapters INT NOT NULL DEFAULT 0,
    message VARCHAR(500) NOT NULL DEFAULT '',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_illustration_book (batch_id, book_key),
    KEY idx_illustration_pending (status, id),
    KEY idx_illustration_batch (batch_id, id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
