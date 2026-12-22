-- V2 感知哈希及旧的匹配记录保留。这里只记录由当前归档生成的特征版本。
CREATE TABLE IF NOT EXISTS eh_gallery_visual_index (
    gid BIGINT NOT NULL PRIMARY KEY,
    algorithm_version INT NOT NULL,
    backend VARCHAR(20) NOT NULL,
    dino_version VARCHAR(100) NOT NULL,
    clip_version VARCHAR(100) NULL,
    labels JSON NULL,
    sample_count INT NOT NULL,
    complete BOOLEAN NOT NULL,
    warning VARCHAR(500) NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_visual_version_ready (algorithm_version, complete)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
