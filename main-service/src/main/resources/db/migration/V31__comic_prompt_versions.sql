CREATE TABLE eh_comic_prompt_versions (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  version INT NOT NULL,
  vision_prompt TEXT NOT NULL,
  layout_prompt TEXT NOT NULL,
  segment_prompt TEXT NOT NULL,
  final_prompt TEXT NOT NULL,
  note VARCHAR(200) NULL,
  active TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY uk_comic_prompt_version(version),
  KEY idx_comic_prompt_active(active, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 旧版本的环境变量只影响记录中的版本标识，提示词文本一直是同一套硬编码默认值。
-- 新版本提示词由提示词表管理，旧记录统一引用默认 v1，避免升级后重跑时找不到版本。
UPDATE eh_comic_content SET prompt_version = '1' WHERE prompt_version <> '1';
