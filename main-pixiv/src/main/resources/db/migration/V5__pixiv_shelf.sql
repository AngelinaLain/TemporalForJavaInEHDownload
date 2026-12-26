ALTER TABLE pixiv_subscriptions ADD COLUMN search_options JSON;
ALTER TABLE pixiv_novels
    ADD COLUMN details JSON,
    ADD COLUMN book_key VARCHAR(140) GENERATED ALWAYS AS (
        IF(NULLIF(komga_book_id,'') IS NULL, CONCAT('n:', novel_id), CONCAT('k:', komga_book_id))
    ) STORED,
    ADD INDEX idx_pixiv_book (book_key, status, series_order);

CREATE TABLE pixiv_tags (
    name VARCHAR(255) NOT NULL PRIMARY KEY,
    translation VARCHAR(512),
    alias VARCHAR(128),
    favorite BOOLEAN NOT NULL DEFAULT FALSE,
    blocked BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE pixiv_novel_tags (
    novel_id BIGINT NOT NULL,
    name VARCHAR(255) NOT NULL,
    PRIMARY KEY(novel_id, name),
    INDEX idx_pixiv_by_tag(name, novel_id),
    FOREIGN KEY(novel_id) REFERENCES pixiv_novels(novel_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

INSERT INTO pixiv_novel_tags(novel_id,name)
SELECT DISTINCT n.novel_id, TRIM(j.tag) COLLATE utf8mb4_0900_as_ci
FROM pixiv_novels n
JOIN JSON_TABLE(COALESCE(n.tags,JSON_ARRAY()), '$[*]'
    COLUMNS(tag VARCHAR(255) CHARACTER SET utf8mb4 PATH '$')) AS j
WHERE TRIM(j.tag) <> '';

INSERT INTO pixiv_tags(name) SELECT DISTINCT name FROM pixiv_novel_tags;
