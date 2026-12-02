CREATE TABLE pixiv_import_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    novel_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    message VARCHAR(2000),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_pixiv_import_events_novel (novel_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO pixiv_import_events(novel_id, status, message, created_at)
SELECT novel_id, status, COALESCE(last_error, '历史记录：此前未保存过程日志'), updated_at
FROM pixiv_novels;
