-- NULL mode means the original request is unknown. A novel's series_id is metadata,
-- not evidence that the user requested the whole series.
ALTER TABLE pixiv_novels
    ADD COLUMN retry_mode VARCHAR(16),
    ADD COLUMN retry_series_id BIGINT,
    ADD COLUMN retry_collection_id BIGINT,
    ADD CONSTRAINT chk_pixiv_retry_request CHECK (
        (retry_mode IS NULL AND retry_series_id IS NULL AND retry_collection_id IS NULL)
        OR (retry_mode IS NOT NULL AND (
            (retry_mode = 'SINGLE' AND retry_series_id IS NULL)
            OR (retry_mode IN ('MERGED', 'SPLIT') AND retry_series_id IS NOT NULL)
        ))
    );
