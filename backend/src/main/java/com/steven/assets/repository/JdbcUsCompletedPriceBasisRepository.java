package com.steven.assets.repository;

import com.steven.assets.model.marketdata.UsPriceBasisReceipt;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Component;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Dividend;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.DividendSnapshot;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Source;
import com.steven.assets.service.port.UsCompletedPriceBasisReadPort;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcUsCompletedPriceBasisRepository implements UsCompletedPriceBasisReadPort {
    private final JdbcTemplate jdbc;

    @Override
    public Optional<UsPriceBasisReceipt> latest(String symbol, LocalDate completedDate, Instant cutoff) {
        return jdbc.query("""
                SELECT evidence_sha256, evidence_json, attempt_id, captured_at, status
                  FROM srpp_us_price_basis_evidence
                 WHERE symbol = ? AND completed_date = ? AND captured_at <= ?
                 ORDER BY captured_at DESC, sequence_id DESC
                 LIMIT 1
                """, (rs, n) -> new UsPriceBasisReceipt(rs.getString("evidence_sha256"), rs.getString("evidence_json"),
                rs.getObject("attempt_id", UUID.class), instant(rs, "captured_at"), rs.getString("status")),
                symbol, completedDate, cutoff.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC))
                .stream().findFirst();
    }

    @Override
    public List<Source> sources(String finmindHash, String nasdaqHash, String yahooHash) {
        return jdbc.query("""
                SELECT receipt_sha256, receipt_json, attempt_id, symbol, completed_date, provider, captured_at,
                       encode(sha256(response_body), 'hex') AS response_sha256, octet_length(response_body) AS bytes
                  FROM srpp_us_price_basis_receipt
                 WHERE receipt_sha256 IN (?, ?, ?)
                """, (rs, n) -> new Source(rs.getString("receipt_sha256"), rs.getString("receipt_json"),
                rs.getObject("attempt_id", UUID.class), rs.getString("symbol"), rs.getObject("completed_date", LocalDate.class),
                rs.getString("provider"), instant(rs, "captured_at"), rs.getString("response_sha256"), rs.getInt("bytes")),
                finmindHash, nasdaqHash, yahooHash);
    }

    @Override
    public String yahooChart(String receiptHash) {
        return jdbc.query("""
                SELECT response_body FROM srpp_us_price_basis_receipt
                 WHERE receipt_sha256 = ? AND provider = 'YAHOO' AND response_body IS NOT NULL
                """, rs -> rs.next() ? new String(rs.getBytes(1), StandardCharsets.UTF_8) : null, receiptHash);
    }

    @Override
    public List<Dividend> activeDividends(String symbol, LocalDate after, LocalDate through) {
        // Do not hide unresolved rows, missing headers or missing components with an inner join.
        LocalDate from = after.plusDays(1);
        return jdbc.query("""
                SELECT h.id, h.canonical_date, h.ex_dividend_date, h.ex_rights_date, h.cash_dividend, h.stock_dividend,
                       h.resolution_status, h.source, h.source_snapshot_id,
                       s.id AS snapshot_id, s.stock_code, s.market, s.provider, s.scope_from, s.scope_to, s.created_at,
                       s.content_hash, s.normalizer_version, s.amount_basis, s.date_groups_complete,
                       e.id AS component_id, e.ex_dividend_date AS cash_date, e.ex_rights_date AS rights_date,
                       e.cash_dividend AS component_cash, e.stock_dividend AS component_stock, e.source_available_at
                  FROM stock_dividend_history h
                  LEFT JOIN stock_dividend_snapshot s ON s.id = h.source_snapshot_id
                  LEFT JOIN stock_dividend_snapshot_event e ON e.snapshot_id = s.id
                       AND (e.ex_dividend_date = h.canonical_date OR e.ex_rights_date = h.canonical_date)
                 WHERE h.stock_code = ? AND h.market = '美股' AND h.event_status = 'ACTIVE'
                   AND (h.canonical_date BETWEEN ? AND ? OR h.ex_dividend_date BETWEEN ? AND ?
                        OR h.ex_rights_date BETWEEN ? AND ?
                        OR (h.canonical_date IS NULL AND h.ex_dividend_date IS NULL AND h.ex_rights_date IS NULL
                            AND h.year BETWEEN ? AND ?))
                """, (rs, n) -> dividend(rs), symbol, from, through, from, through, from, through,
                after.getYear(), through.getYear());
    }

    private static Dividend dividend(ResultSet row) throws SQLException {
        DividendSnapshot snapshot = row.getObject("snapshot_id") == null ? null : new DividendSnapshot(
                row.getLong("snapshot_id"), row.getString("stock_code"), row.getString("market"),
                row.getString("provider"), row.getObject("scope_from", LocalDate.class),
                row.getObject("scope_to", LocalDate.class), instant(row, "created_at"), row.getString("content_hash"),
                row.getInt("normalizer_version"), row.getString("amount_basis"), row.getBoolean("date_groups_complete"));
        Component component = row.getObject("component_id") == null ? null : new Component(
                row.getLong("component_id"), row.getObject("cash_date", LocalDate.class),
                row.getObject("rights_date", LocalDate.class), row.getBigDecimal("component_cash"),
                row.getBigDecimal("component_stock"), instant(row, "source_available_at"));
        return new Dividend(row.getLong("id"), row.getObject("canonical_date", LocalDate.class),
                row.getObject("ex_dividend_date", LocalDate.class), row.getObject("ex_rights_date", LocalDate.class),
                row.getBigDecimal("cash_dividend"), row.getBigDecimal("stock_dividend"),
                row.getString("resolution_status"), row.getString("source"),
                row.getObject("source_snapshot_id", Long.class), snapshot, component);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }
}
