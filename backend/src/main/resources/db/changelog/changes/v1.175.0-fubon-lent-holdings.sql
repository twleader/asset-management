--liquibase formatted sql
--changeset steven:v1.175.0-fubon-lent-holdings
--comment: Task 659 records verified Fubon lent positions separately from cash stock holdings.

CREATE TABLE IF NOT EXISTS fubon_lent_holding (
    snapshot_id BIGINT NOT NULL REFERENCES asset_snapshot(id) ON DELETE CASCADE,
    stock_code VARCHAR(20) NOT NULL,
    lent_shares BIGINT NOT NULL CHECK (lent_shares BETWEEN 0 AND 9999999999),
    reference_cash_shares BIGINT NOT NULL CHECK (reference_cash_shares BETWEEN 0 AND 9999999999),
    confirmed_at TIMESTAMPTZ NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    requires_reconfirmation BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (snapshot_id, stock_code)
);
