--liquibase formatted sql
--changeset steven:v1.174.0-srpp-voo-completed-evidence splitStatements:false
--comment: Task 652 append-only VOO completed price basis, original sources and explicit failure receipts.
CREATE TABLE IF NOT EXISTS srpp_voo_completed_evidence (
    sequence_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schema_version INTEGER NOT NULL CHECK (schema_version = 1),
    symbol VARCHAR(10) NOT NULL CHECK (symbol = 'VOO'),
    completed_date DATE NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('VERIFIED', 'UNAVAILABLE')),
    reason TEXT,
    evidence_json TEXT NOT NULL CHECK (octet_length(evidence_json) <= 262144),
    evidence_sha256 VARCHAR(64) NOT NULL
        CHECK (evidence_sha256 = encode(sha256(convert_to(evidence_json, 'UTF8')), 'hex')),
    raw_sources_json TEXT NOT NULL CHECK (octet_length(raw_sources_json) <= 17000000),
    raw_sources_sha256 VARCHAR(64) NOT NULL
        CHECK (raw_sources_sha256 = encode(sha256(convert_to(raw_sources_json, 'UTF8')), 'hex')),
    CHECK ((status = 'VERIFIED' AND reason IS NULL)
        OR (status = 'UNAVAILABLE' AND reason IS NOT NULL AND reason ~ '^VOO_[A-Z0-9_]{1,88}$'))
);

CREATE INDEX IF NOT EXISTS srpp_voo_completed_evidence_asof
    ON srpp_voo_completed_evidence (symbol, schema_version, completed_date, captured_at DESC, sequence_id DESC);

CREATE OR REPLACE FUNCTION reject_srpp_voo_completed_evidence_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'srpp_voo_completed_evidence is append-only';
END;
$$;

CREATE OR REPLACE TRIGGER srpp_voo_completed_evidence_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON srpp_voo_completed_evidence
    FOR EACH STATEMENT EXECUTE FUNCTION reject_srpp_voo_completed_evidence_mutation();
