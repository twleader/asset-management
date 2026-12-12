package com.steven.assets.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import com.steven.assets.service.investmentreport.InvestmentReport;
import com.steven.assets.service.investmentreport.InvestmentReportStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcInvestmentReportStore implements InvestmentReportStore {
    private static final String SUMMARY =
            "id, run_key, report_date, session, consumer, kind, status, title, created_at, content_sha256";
    private final JdbcTemplate jdbc;

    public JdbcInvestmentReportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertIfAbsent(InvestmentReport.Content report, String contentSha256) {
        jdbc.update("""
                INSERT INTO investment_report
                    (run_key, report_date, session, consumer, kind, status, title, html, plain_text, content_sha256)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (run_key) DO NOTHING
                """, report.runKey(), report.reportDate(), report.session(), report.consumer(), report.kind(),
                report.status(), report.title(), report.html(), report.text(), contentSha256);
    }

    @Override
    public Optional<InvestmentReport.Entry> findByRunKey(String runKey) {
        return jdbc.query("SELECT " + SUMMARY + ", html, plain_text FROM investment_report WHERE run_key = ?",
                JdbcInvestmentReportStore::entry, runKey).stream().findFirst();
    }

    @Override
    public Optional<InvestmentReport.Entry> findById(long id) {
        return jdbc.query("SELECT " + SUMMARY + ", html, plain_text FROM investment_report WHERE id = ?",
                JdbcInvestmentReportStore::entry, id).stream().findFirst();
    }

    @Override
    public List<InvestmentReport.Summary> listByDate(LocalDate date) {
        return jdbc.query("SELECT " + SUMMARY
                        + " FROM investment_report WHERE report_date = ? ORDER BY created_at DESC, id DESC",
                JdbcInvestmentReportStore::summary, date);
    }

    private static InvestmentReport.Entry entry(ResultSet result, int row) throws SQLException {
        return new InvestmentReport.Entry(summary(result, row), result.getString("html"), result.getString("plain_text"));
    }

    private static InvestmentReport.Summary summary(ResultSet result, int row) throws SQLException {
        return new InvestmentReport.Summary(result.getLong("id"), result.getString("run_key"),
                result.getObject("report_date", LocalDate.class), result.getString("session"),
                result.getString("consumer"), result.getString("kind"), result.getString("status"),
                result.getString("title"), result.getTimestamp("created_at").toInstant(),
                result.getString("content_sha256"));
    }
}
