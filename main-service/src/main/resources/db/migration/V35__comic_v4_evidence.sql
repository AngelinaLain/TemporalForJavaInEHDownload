-- Page facts are durable even when no chapter or final summary can be generated.
CREATE TABLE eh_comic_v4_evidence (
    run_id CHAR(36) NOT NULL,
    gid BIGINT NOT NULL,
    page_no INT NOT NULL,
    perceptual_hash CHAR(16),
    center_hash CHAR(16),
    role_json JSON NOT NULL,
    dialogue MEDIUMTEXT NOT NULL,
    scene JSON,
    included BOOLEAN NOT NULL,
    PRIMARY KEY (run_id,page_no),
    KEY idx_v4_book (gid,run_id),
    KEY idx_v4_template (perceptual_hash,center_hash,gid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
