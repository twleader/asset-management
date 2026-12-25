package com.steven.assets.repository;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.StoredProjection;
import com.steven.assets.service.srpp.report.SrppReportRetentionStore;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public class SrppReportRetentionRepository implements SrppReportRetentionStore {
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    /**
     * 沒有第 10 個日期時子查詢為 NULL，比較結果不成立，因此不刪。
     * 代表 package 的排序與 visitUnlinkedReportReservationMetadata 相同。
     */
    private static final String EXPIRED_TW = """
            WITH protected_base AS (
              SELECT id FROM (
                SELECT id,row_number() OVER (PARTITION BY owner_user_id ORDER BY captured_at,id) AS position
                FROM srpp_report_calculation_base WHERE trading_date=?) first_base
              WHERE position=1
              UNION ALL
              SELECT id FROM (
                SELECT id,row_number() OVER (PARTITION BY owner_user_id ORDER BY captured_at,id) AS position
                FROM srpp_report_calculation_base WHERE trading_date=? AND report_slot='09:05') opening
              WHERE position<=10
              UNION ALL
              SELECT shared_calculation_id FROM srpp_report_calculation_package WHERE id=ANY(?)
            ), candidate AS (
              SELECT b.id,b.trading_date FROM srpp_report_calculation_base b
              WHERE b.trading_date < (SELECT DISTINCT trading_date FROM srpp_report_calculation_base
                                      ORDER BY trading_date DESC OFFSET 9 LIMIT 1)
                AND (b.trading_date,b.id) > (?,?)
                AND NOT EXISTS (SELECT 1 FROM protected_base k WHERE k.id=b.id)
                AND EXISTS (SELECT 1 FROM srpp_report_calculation_package p WHERE p.shared_calculation_id=b.id)
              ORDER BY b.trading_date,b.id LIMIT ?)
            SELECT p.*,s.metadata_sha256,s.projection_version,s.projection_jcs,s.projection_checksum
            FROM candidate c
            CROSS JOIN LATERAL (
              SELECT id,shared_calculation_id,owner_user_id,consumer,trading_date,report_slot,policy_bundle_sha256,
                     swagger_sha256,calculator_version,consumer_state_sha256,input_snapshot_sha256,content_sha256,
                     status,published_at
              FROM srpp_report_calculation_package WHERE shared_calculation_id=c.id
              ORDER BY published_at,id LIMIT 1) p
            LEFT JOIN srpp_report_reservation_projection s ON s.package_id=p.id AND s.owner_user_id=p.owner_user_id
            ORDER BY c.trading_date,c.id
            """;
    private static final String DELETE_US = """
            DELETE FROM srpp_us_report_package WHERE id IN (
              SELECT p.id FROM srpp_us_report_package p
              WHERE p.session_date < (SELECT DISTINCT session_date FROM srpp_us_report_package
                                      ORDER BY session_date DESC OFFSET 9 LIMIT 1)
                AND NOT EXISTS (SELECT 1 FROM srpp_us_watch_transition t WHERE t.package_id=p.id)
              ORDER BY p.session_date,p.id LIMIT ?)
            """;
    private final JdbcTemplate jdbc;

    public SrppReportRetentionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Candidate> expiredTwBases(Cursor after, Set<UUID> referencedRuns,
                                          LocalDate firstBaseDate, LocalDate openingDate) {
        return jdbc.query(EXPIRED_TW, statement -> {
            statement.setObject(1, firstBaseDate);
            statement.setObject(2, openingDate);
            setUuids(statement, 3, referencedRuns);
            statement.setObject(4, after.tradingDate());
            statement.setObject(5, after.baseId());
            statement.setInt(6, BATCH_SIZE);
        }, (row, number) -> candidate(row));
    }

    @Override
    public int deleteTwBases(Collection<UUID> baseIds) {
        allowPurge();
        try {
            // 美股預留讀取先取 metadata 再讀原文；已開始的讀取持有 ACCESS SHARE，不可在它中途刪除。
            jdbc.execute("LOCK TABLE srpp_report_calculation_package IN ACCESS EXCLUSIVE MODE NOWAIT");
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql
                    && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                throw new LockUnavailable(failure);
            }
            throw failure;
        }
        jdbc.update("DELETE FROM srpp_report_calculation_package WHERE shared_calculation_id=ANY(?)",
                statement -> setUuids(statement, 1, baseIds));
        return jdbc.update("DELETE FROM srpp_report_calculation_base WHERE id=ANY(?)",
                statement -> setUuids(statement, 1, baseIds));
    }

    @Override
    public int deleteExpiredUsPackages() {
        allowPurge();
        return jdbc.update(DELETE_US, BATCH_SIZE);
    }

    private void allowPurge() {
        jdbc.queryForObject("SELECT set_config('srpp.report_purge','on',true)", String.class);
    }

    private static void setUuids(PreparedStatement statement, int index, Collection<UUID> ids) throws SQLException {
        statement.setArray(index, statement.getConnection().createArrayOf("uuid", ids.toArray()));
    }

    /** 欄位取法須與 SrppReportRepository.reservationRef 相同，否則 metadata hash 不符。 */
    private static Candidate candidate(ResultSet row) throws SQLException {
        var source = new SourceIdentity(row.getLong("owner_user_id"), row.getObject("id", UUID.class),
                row.getObject("shared_calculation_id", UUID.class), row.getString("consumer"),
                row.getDate("trading_date").toLocalDate(), row.getString("report_slot"),
                row.getString("policy_bundle_sha256"), row.getString("swagger_sha256"),
                row.getString("calculator_version"), row.getString("consumer_state_sha256"),
                row.getString("input_snapshot_sha256"), row.getString("content_sha256"), row.getString("status"),
                row.getTimestamp("published_at").toInstant());
        String metadata = row.getString("metadata_sha256");
        return new Candidate(source, metadata == null ? Optional.empty() : Optional.of(new Summary(metadata,
                row.getInt("projection_version"),
                new StoredProjection(row.getString("projection_jcs"), row.getString("projection_checksum")))));
    }
}
