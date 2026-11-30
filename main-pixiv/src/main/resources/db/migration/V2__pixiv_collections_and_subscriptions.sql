CREATE TABLE pixiv_collections (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    description VARCHAR(1000),
    komga_collection_id VARCHAR(128),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_pixiv_collection_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE pixiv_collection_items (
    collection_id BIGINT NOT NULL,
    novel_id BIGINT NOT NULL,
    series_id BIGINT,
    komga_book_id VARCHAR(128),
    archive_path VARCHAR(2048),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (collection_id, novel_id),
    CONSTRAINT fk_pixiv_collection_item_collection FOREIGN KEY (collection_id)
        REFERENCES pixiv_collections(id) ON DELETE CASCADE,
    KEY idx_pixiv_collection_item_novel (novel_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE pixiv_subscriptions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    scope VARCHAR(16) NOT NULL DEFAULT 'SEARCH',
    keyword VARCHAR(200) NOT NULL DEFAULT '',
    tags JSON NOT NULL,
    author_id VARCHAR(64),
    author_name VARCHAR(255),
    search_target VARCHAR(40) NOT NULL DEFAULT 'partial_match_for_tags',
    series_id BIGINT,
    series_title VARCHAR(512),
    interval_minutes INT NOT NULL DEFAULT 60,
    max_pages INT NOT NULL DEFAULT 3,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    auto_import BOOLEAN NOT NULL DEFAULT TRUE,
    initial_mode VARCHAR(16) NOT NULL DEFAULT 'NEW_ONLY',
    initial_scan_done BOOLEAN NOT NULL DEFAULT FALSE,
    collection_id BIGINT,
    next_poll_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_poll_at DATETIME(3),
    last_success_at DATETIME(3),
    last_error VARCHAR(1000),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT chk_pixiv_subscription_scope CHECK (scope IN ('SEARCH','SERIES')),
    CONSTRAINT chk_pixiv_subscription_initial CHECK (initial_mode IN ('NEW_ONLY','CURRENT')),
    CONSTRAINT fk_pixiv_subscription_collection FOREIGN KEY (collection_id)
        REFERENCES pixiv_collections(id) ON DELETE SET NULL,
    INDEX idx_pixiv_subscription_due (enabled, next_poll_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE pixiv_subscription_items (
    subscription_id BIGINT NOT NULL,
    novel_id BIGINT NOT NULL,
    series_id BIGINT,
    title VARCHAR(512),
    status VARCHAR(24) NOT NULL DEFAULT 'DISCOVERED',
    discovered_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (subscription_id, novel_id),
    CONSTRAINT fk_pixiv_subscription_item_subscription FOREIGN KEY (subscription_id)
        REFERENCES pixiv_subscriptions(id) ON DELETE CASCADE,
    INDEX idx_pixiv_subscription_item_status (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
