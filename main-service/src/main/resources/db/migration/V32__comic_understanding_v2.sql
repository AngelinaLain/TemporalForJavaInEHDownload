ALTER TABLE eh_comic_content
  MODIFY direction VARCHAR(4) NOT NULL,
  ADD COLUMN algorithm_version TINYINT NOT NULL DEFAULT 1,
  ADD COLUMN orientation VARCHAR(12) NOT NULL DEFAULT 'auto',
  ADD COLUMN quality JSON NULL;

-- One snapshot per run. Keep page geometry and OCR candidates together for exact replay.
CREATE TABLE eh_comic_analysis_run (
  run_id CHAR(36) PRIMARY KEY,
  gid BIGINT NOT NULL,
  algorithm_version TINYINT NOT NULL,
  prompt_version VARCHAR(32) NOT NULL,
  mode VARCHAR(16) NOT NULL,
  status VARCHAR(24) NOT NULL,
  draft JSON,
  quality JSON,
  models JSON,
  options JSON,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_run_book(gid,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE eh_comic_page_layout (
  run_id CHAR(36) NOT NULL,
  gid BIGINT NOT NULL,
  page_no INT NOT NULL,
  evidence_key CHAR(64) NOT NULL,
  detail JSON NOT NULL,
  PRIMARY KEY(run_id,page_no),
  KEY idx_layout_book(gid,run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE eh_comic_correction (
  gid BIGINT NOT NULL,
  page_no INT NOT NULL,
  evidence_key CHAR(64) NOT NULL,
  block_id VARCHAR(40) NOT NULL,
  corrected VARCHAR(1000) NOT NULL,
  PRIMARY KEY(gid,page_no,evidence_key,block_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE eh_comic_stage_cache (
  gid BIGINT NOT NULL,
  cache_key CHAR(64) NOT NULL,
  result JSON NOT NULL,
  PRIMARY KEY(gid,cache_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE eh_comic_chapter (
  run_id CHAR(36) NOT NULL,
  chapter_no INT NOT NULL,
  pages JSON NOT NULL,
  story JSON NOT NULL,
  PRIMARY KEY(run_id,chapter_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
