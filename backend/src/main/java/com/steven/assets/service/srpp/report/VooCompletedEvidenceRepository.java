package com.steven.assets.service.srpp.report;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/** Reads the latest exact-date attempt, including failed attempts. */
@Repository
public class VooCompletedEvidenceRepository {
    private static final String LATEST = """
            SELECT schema_version, captured_at, status, reason, evidence_json, evidence_sha256,
                   raw_sources_json, raw_sources_sha256
              FROM srpp_voo_completed_evidence
             WHERE symbol = 'VOO' AND completed_date = ? AND captured_at <= ?
             ORDER BY captured_at DESC, sequence_id DESC
             LIMIT 1
            """;

    private final JdbcTemplate jdbc;

    public VooCompletedEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Attempt> findLatest(LocalDate completedDate, Instant cutoff) {
        return jdbc.query(LATEST, (rs, index) -> new Attempt(rs.getInt("schema_version"),
                rs.getObject("captured_at", OffsetDateTime.class).toInstant(), rs.getString("status"),
                rs.getString("reason"), rs.getString("evidence_json"), rs.getString("evidence_sha256"),
                rs.getString("raw_sources_json"), rs.getString("raw_sources_sha256")),
                completedDate, cutoff.atOffset(ZoneOffset.UTC)).stream().findFirst();
    }

    public record Attempt(int schemaVersion, Instant capturedAt, String status, String reason, String evidenceJson,
                          String evidenceSha256, String rawSourcesJson, String rawSourcesSha256) {}
}
