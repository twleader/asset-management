--liquibase formatted sql
--changeset steven:v1.172.0-srpp-report-reservation-projection
--comment: Task 647 intentionally stores reconstructable, already verified projections of immutable packages.
CREATE TABLE IF NOT EXISTS srpp_report_reservation_projection (
    package_id uuid PRIMARY KEY REFERENCES srpp_report_calculation_package(id) ON DELETE CASCADE,
    owner_user_id bigint NOT NULL CHECK (owner_user_id BETWEEN 1 AND 9007199254740991),
    metadata_sha256 char(64) NOT NULL CHECK (metadata_sha256 ~ '^[0-9a-f]{64}$'),
    projection_version integer NOT NULL CHECK (projection_version > 0),
    projection_jcs text NOT NULL CHECK (octet_length(projection_jcs) BETWEEN 2 AND 65536),
    projection_checksum char(64) NOT NULL CHECK (projection_checksum ~ '^[0-9a-f]{64}$')
);
