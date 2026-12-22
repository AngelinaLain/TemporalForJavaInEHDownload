ALTER TABLE eh_galleries ADD COLUMN summary_source VARCHAR(32) NULL;

CREATE TABLE eh_comic_content (
  gid BIGINT PRIMARY KEY,
  run_id CHAR(36) NOT NULL,
  mode VARCHAR(16) NOT NULL,
  lang VARCHAR(16) NOT NULL,
  direction VARCHAR(3) NOT NULL,
  status VARCHAR(24) NOT NULL,
  original_summary TEXT,
  original_source VARCHAR(32),
  archive_prior TEXT,
  komga_prior TEXT,
  current_summary TEXT,
  draft JSON,
  models JSON,
  prompt_version VARCHAR(32) NOT NULL,
  source VARCHAR(24),
  processed INT NOT NULL DEFAULT 0,
  total INT NOT NULL DEFAULT 0,
  failures JSON,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  timing JSON,
  last_error VARCHAR(250),
  archive_status VARCHAR(40) NOT NULL DEFAULT 'OFF',
  komga_status VARCHAR(40) NOT NULL DEFAULT 'OFF',
  sync_from TEXT,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  KEY idx_content_queue(status,updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE eh_comic_page_cache (
  gid BIGINT NOT NULL,
  page_no INT NOT NULL,
  cache_key CHAR(64) NOT NULL,
  kind VARCHAR(10) NOT NULL,
  evidence JSON NOT NULL,
  PRIMARY KEY(gid,page_no,kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
