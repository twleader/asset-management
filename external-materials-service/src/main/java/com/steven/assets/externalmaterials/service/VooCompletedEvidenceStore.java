package com.steven.assets.externalmaterials.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
class VooCompletedEvidenceStore {
    // Never filter on status here. A newer failure supersedes an older success.
    private static final String LATEST = """
            SELECT status, reason, evidence_sha256, raw_sources_sha256 FROM srpp_voo_completed_evidence
             WHERE symbol = 'VOO' AND schema_version = 1 AND completed_date = ? AND captured_at <= ?
             ORDER BY captured_at DESC, sequence_id DESC LIMIT 1
            """;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    VooCompletedEvidenceStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
    }

    List<VooCompletedEvidenceProof.CashRow> canonicalCash(LocalDate first, LocalDate target, Instant capturedAt) {
        return jdbc.query("""
            SELECT h.canonical_date, h.cash_dividend, h.stock_dividend, h.id, h.source_snapshot_id, h.source,
                   s.content_hash, matching.cash,
                   (h.resolution_status = 'RESOLVED'
                    AND h.ex_dividend_date = h.canonical_date AND h.ex_rights_date IS NULL
                    AND s.provider = 'VANGUARD_ISSUER' AND s.stock_code = 'VOO' AND s.market = '美股'
                    AND s.normalizer_version = 2 AND s.amount_basis = 'NOMINAL_PER_EX_DATE'
                    AND s.date_groups_complete AND h.canonical_date BETWEEN s.scope_from AND s.scope_to
                    AND s.created_at <= ? AND matching.cash_only) AS qualified
              FROM stock_dividend_history h
              LEFT JOIN stock_dividend_snapshot s ON s.id = h.source_snapshot_id
              LEFT JOIN LATERAL (
                  SELECT sum(e.cash_dividend) AS cash,
                         bool_and(e.cash_dividend IS NOT NULL AND e.cash_dividend > 0
                                  AND e.stock_dividend IS NOT NULL AND e.stock_dividend = 0
                                  AND e.ex_rights_date IS NULL) AS cash_only
                    FROM stock_dividend_snapshot_event e
                   WHERE e.snapshot_id = s.id AND e.ex_dividend_date = h.canonical_date
              ) matching ON true
             WHERE h.stock_code = 'VOO' AND h.market = '美股' AND h.event_status = 'ACTIVE'
               AND (h.canonical_date BETWEEN ? AND ?
                    OR h.ex_dividend_date BETWEEN ? AND ?
                    OR h.ex_rights_date BETWEEN ? AND ?
                    OR (h.canonical_date IS NULL AND h.ex_dividend_date IS NULL AND h.ex_rights_date IS NULL
                        AND h.year BETWEEN ? AND ?))
            """, (rs, row) -> new VooCompletedEvidenceProof.CashRow(
                rs.getObject("canonical_date", LocalDate.class), rs.getBigDecimal("cash_dividend"),
                rs.getBigDecimal("stock_dividend"), rs.getLong("id"), rs.getLong("source_snapshot_id"),
                rs.getString("source"), rs.getString("content_hash"), rs.getBoolean("qualified"),
                rs.getBigDecimal("cash")),
            OffsetDateTime.ofInstant(capturedAt, ZoneOffset.UTC), first, target, first, target, first, target,
            first.getYear(), target.getYear());
    }

    boolean verified(LocalDate day, Instant cutoff) {
        var asOf = OffsetDateTime.ofInstant(cutoff.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        return Boolean.TRUE.equals(jdbc.query(LATEST,
                rs -> rs.next() && "VERIFIED".equals(rs.getString(1)), day, asOf));
    }

    void append(LocalDate day, Instant capturedAt, String reason, String body, String raw) {
        String status = reason == null ? "VERIFIED" : "UNAVAILABLE";
        String bodyHash = VooCompletedEvidenceProof.hash(body);
        String rawHash = VooCompletedEvidenceProof.hash(raw);
        var captureTime = OffsetDateTime.ofInstant(capturedAt, ZoneOffset.UTC);
        transactions.executeWithoutResult(tx -> {
            jdbc.query("SELECT pg_advisory_xact_lock(652, ?)", rs -> null, Math.toIntExact(day.toEpochDay()));
            boolean repeat = jdbc.query(LATEST,
                rs -> rs.next() && status.equals(rs.getString(1)) && Objects.equals(reason, rs.getString(2))
                    && bodyHash.equals(rs.getString(3)) && rawHash.equals(rs.getString(4)), day, captureTime);
            if (!repeat) {
                jdbc.update("""
                    INSERT INTO srpp_voo_completed_evidence
                        (schema_version, symbol, completed_date, captured_at, status, reason,
                         evidence_json, evidence_sha256, raw_sources_json, raw_sources_sha256)
                    VALUES (1, 'VOO', ?, ?, ?, ?, ?, ?, ?, ?)
                    """, day, captureTime, status, reason, body, bodyHash, raw, rawHash);
            }
        });
    }
}
