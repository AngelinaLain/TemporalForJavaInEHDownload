CREATE TABLE IF NOT EXISTS eh_comic_benchmark (
    id CHAR(36) PRIMARY KEY,
    label VARCHAR(80) NOT NULL,
    judge VARCHAR(255) NOT NULL,
    samples JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_bench_time(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS eh_comic_trial (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    batch_id CHAR(36) NOT NULL,
    sample_no INT NOT NULL,
    model VARCHAR(128) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'QUEUED',
    started_at DATETIME(3),
    finished_at DATETIME(3),
    result JSON,
    error VARCHAR(256),
    rating TINYINT,
    note VARCHAR(1000),
    reviewed_at DATETIME(3),
    UNIQUE KEY uk_trial(batch_id,sample_no,model),
    KEY idx_trials(state,id),
    CONSTRAINT fk_trial_batch FOREIGN KEY (batch_id) REFERENCES eh_comic_benchmark(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
