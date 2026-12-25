package com.steven.assets.repository;

import com.steven.assets.service.BackupFormatCutover;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/** 讀取 Liquibase 執行紀錄。dateexecuted 不含時區，由 JVM 時區為 Asia/Taipei 的連線以 NOW() 寫入。 */
@Repository
public class JdbcBackupFormatCutover implements BackupFormatCutover {
    static final String CHANGESET_ID = "v1.182.0-timestamps-with-time-zone";

    private final JdbcTemplate jdbc;

    public JdbcBackupFormatCutover(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Instant> timestampsConvertedAt() {
        List<OffsetDateTime> rows = jdbc.query("""
                SELECT dateexecuted AT TIME ZONE 'Asia/Taipei' AS executed_at
                FROM databasechangelog WHERE id = ? AND author = 'steven'
                ORDER BY dateexecuted DESC LIMIT 1
                """, (rs, rowNum) -> rs.getObject("executed_at", OffsetDateTime.class), CHANGESET_ID);
        return rows.stream().findFirst().map(OffsetDateTime::toInstant);
    }
}
