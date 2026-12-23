-- Keep the generated evidence immutable per analysis. The current job owns publication status.
CREATE TABLE eh_comic_profile (
    run_id CHAR(36) NOT NULL PRIMARY KEY,
    gid BIGINT NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    document JSON NOT NULL,
    vector_data JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_profile_gid (gid, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Serialize revision allocation in publication transactions to prevent out-of-order commit gaps.
CREATE TABLE eh_comic_revision (
    id TINYINT PRIMARY KEY,
    revision BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT INTO eh_comic_revision VALUES (1,0);
CREATE TABLE eh_comic_profile_change (
    revision BIGINT NOT NULL PRIMARY KEY,
    gid BIGINT NOT NULL,
    run_id CHAR(36) NOT NULL,
    operation VARCHAR(8) NOT NULL,
    changed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_profile_change_gid (gid, revision)
) ENGINE=InnoDB;
