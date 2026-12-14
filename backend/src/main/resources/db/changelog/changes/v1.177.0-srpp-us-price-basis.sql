--liquibase formatted sql
--changeset steven:v1.177.0-srpp-us-price-basis splitStatements:false
--comment: Task 664 immutable US source responses and one terminal success or failure per attempt.
CREATE TABLE IF NOT EXISTS srpp_us_price_basis_receipt (
    receipt_sha256 CHAR(64) PRIMARY KEY
        CHECK (receipt_sha256 = encode(sha256(convert_to(receipt_json, 'UTF8')), 'hex')),
    attempt_id UUID NOT NULL,
    symbol TEXT NOT NULL,
    completed_date DATE NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    provider TEXT NOT NULL CHECK (provider IN ('FINMIND', 'NASDAQ', 'YAHOO')),
    receipt_json TEXT NOT NULL CHECK (octet_length(receipt_json) <= 16384),
    response_body BYTEA CHECK (octet_length(response_body) <= 2097152),
    CHECK (response_body IS NULL OR
        (receipt_json::jsonb ->> 'responseSha256') IS NOT DISTINCT FROM encode(sha256(response_body), 'hex'))
);

CREATE TABLE IF NOT EXISTS srpp_us_price_basis_evidence (
    sequence_id BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,
    evidence_sha256 CHAR(64) PRIMARY KEY
        CHECK (evidence_sha256 = encode(sha256(convert_to(evidence_json, 'UTF8')), 'hex')),
    attempt_id UUID NOT NULL UNIQUE,
    status TEXT NOT NULL CHECK (status IN ('VERIFIED', 'UNAVAILABLE')),
    symbol TEXT NOT NULL,
    completed_date DATE NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    evidence_json TEXT NOT NULL CHECK (octet_length(evidence_json) <= 262144)
);

CREATE INDEX IF NOT EXISTS idx_srpp_us_price_basis_evidence_lookup
    ON srpp_us_price_basis_evidence (symbol, completed_date, captured_at DESC, sequence_id DESC);

CREATE INDEX IF NOT EXISTS idx_srpp_us_price_basis_receipt_attempt
    ON srpp_us_price_basis_receipt (attempt_id, provider);

CREATE OR REPLACE FUNCTION reject_srpp_us_price_basis_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$;

CREATE OR REPLACE TRIGGER srpp_us_price_basis_receipt_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON srpp_us_price_basis_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION reject_srpp_us_price_basis_mutation();

CREATE OR REPLACE TRIGGER srpp_us_price_basis_evidence_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON srpp_us_price_basis_evidence
    FOR EACH STATEMENT EXECUTE FUNCTION reject_srpp_us_price_basis_mutation();
