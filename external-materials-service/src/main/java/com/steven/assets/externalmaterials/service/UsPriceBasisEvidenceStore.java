package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Attempt;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.CashRecord;
import com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.Receipt;
import com.steven.assets.externalmaterials.service.port.UsPriceBasisEvidencePort;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.steven.assets.externalmaterials.model.marketdata.UsPriceBasisData.sha256;

@Repository
class UsPriceBasisEvidenceStore implements UsPriceBasisEvidencePort {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    UsPriceBasisEvidenceStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
    }

    @Override
    public boolean verified(String symbol, LocalDate date) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT status FROM srpp_us_price_basis_evidence
                WHERE symbol=? AND completed_date=?
                ORDER BY captured_at DESC, sequence_id DESC LIMIT 1
                """, rs -> rs.next() && "VERIFIED".equals(rs.getString(1)), symbol, date));
    }

    @Override
    public List<CashRecord> cashRecords(String symbol, LocalDate after, LocalDate through, Instant cutoff) {
        return jdbc.query("""
                SELECT h.id, h.canonical_date, h.cash_dividend, h.stock_dividend, h.source, h.source_snapshot_id,
                       s.content_hash, grouped.cash,
                       (h.resolution_status='RESOLVED' AND h.ex_dividend_date=h.canonical_date
                        AND h.ex_rights_date IS NULL AND s.provider=h.source AND s.market=h.market
                        AND s.stock_code=h.stock_code AND s.normalizer_version=2
                        AND s.amount_basis='NOMINAL_PER_EX_DATE' AND s.date_groups_complete
                        AND h.canonical_date BETWEEN s.scope_from AND s.scope_to
                        AND s.created_at<=? AND grouped.cash_only) AS qualified
                  FROM stock_dividend_history h
                  LEFT JOIN stock_dividend_snapshot s ON s.id=h.source_snapshot_id
                  LEFT JOIN LATERAL (
                       SELECT sum(e.cash_dividend) AS cash, bool_and(
                           e.cash_dividend IS NOT NULL AND e.cash_dividend>0
                           AND e.stock_dividend IS NOT NULL AND e.stock_dividend=0 AND e.ex_rights_date IS NULL
                           AND (e.source_available_at IS NULL OR e.source_available_at<=?)) AS cash_only
                         FROM stock_dividend_snapshot_event e
                        WHERE e.snapshot_id=s.id AND (e.ex_dividend_date=h.canonical_date OR e.ex_rights_date=h.canonical_date)
                  ) grouped ON true
                 WHERE h.stock_code=? AND h.market='美股' AND h.event_status='ACTIVE'
                   AND (h.canonical_date BETWEEN ? AND ? OR h.ex_dividend_date BETWEEN ? AND ?
                       OR h.ex_rights_date BETWEEN ? AND ?
                       OR (h.canonical_date IS NULL AND h.ex_dividend_date IS NULL AND h.ex_rights_date IS NULL
                           AND h.year BETWEEN ? AND ?))
                 ORDER BY h.canonical_date, h.id
                """, (rs, n) -> new CashRecord(rs.getLong("id"), rs.getObject("canonical_date", LocalDate.class),
                rs.getBigDecimal("cash_dividend"), rs.getBigDecimal("stock_dividend"), rs.getString("source"),
                rs.getLong("source_snapshot_id"), rs.getString("content_hash"), rs.getBoolean("qualified"),
                rs.getBigDecimal("cash")), utc(cutoff), utc(cutoff), symbol, after.plusDays(1), through,
                after.plusDays(1), through, after.plusDays(1), through, after.getYear(), through.getYear());
    }

    @Override
    public void append(Attempt attempt, List<Receipt> receipts, Instant at, String status, String evidence) {
        // A reader can observe only a complete attempt. A retry of the same content is idempotent.
        transactions.executeWithoutResult(tx -> {
            for (Receipt receipt : receipts) {
                jdbc.update("""
                        INSERT INTO srpp_us_price_basis_receipt
                          (receipt_sha256,attempt_id,symbol,completed_date,captured_at,provider,receipt_json,response_body)
                        VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (receipt_sha256) DO NOTHING
                        """, receipt.hash(), attempt.id(), attempt.symbol(), attempt.date(), utc(receipt.capturedAt()),
                        receipt.provider(), receipt.json(), receipt.body());
            }
            jdbc.update("""
                    INSERT INTO srpp_us_price_basis_evidence
                      (evidence_sha256,attempt_id,symbol,completed_date,captured_at,status,evidence_json)
                    VALUES (?,?,?,?,?,?,?) ON CONFLICT (evidence_sha256) DO NOTHING
                    """, sha256(evidence.getBytes(StandardCharsets.UTF_8)), attempt.id(), attempt.symbol(), attempt.date(),
                    utc(at), status, evidence);
        });
    }

    private static OffsetDateTime utc(Instant at) {
        return OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
