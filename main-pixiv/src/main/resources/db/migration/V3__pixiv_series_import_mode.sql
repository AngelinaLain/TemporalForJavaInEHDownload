ALTER TABLE pixiv_subscriptions
    ADD COLUMN series_import_mode VARCHAR(16) NOT NULL DEFAULT 'MERGED' AFTER initial_mode;

ALTER TABLE pixiv_subscriptions
    ADD CONSTRAINT chk_pixiv_subscription_series_mode
        CHECK (series_import_mode IN ('MERGED', 'SPLIT'));
