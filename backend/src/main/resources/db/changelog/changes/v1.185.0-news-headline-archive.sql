--liquibase formatted sql

--changeset steven:v1.185.0-news-headline-archive
-- Task 714：過期新聞由 news_headline 移到本表保留，供日後離線標註與訓練；線上功能不讀，故不建其他索引。
CREATE TABLE IF NOT EXISTS news_headline_archive (
    dedupe_key    VARCHAR(64)   PRIMARY KEY,
    title         VARCHAR(500)  NOT NULL,
    source        VARCHAR(100)  NOT NULL,
    url           VARCHAR(1024) NOT NULL,
    category      VARCHAR(32)   NOT NULL,
    region        VARCHAR(16),
    summary       TEXT,
    published_at  TIMESTAMPTZ   NOT NULL,
    fetched_at    TIMESTAMPTZ   NOT NULL,
    archived_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);
--rollback DROP TABLE IF EXISTS news_headline_archive;
