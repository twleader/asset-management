package com.steven.assets.apierrorlog;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class InvestmentReportOperationSeedPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void insertAndRepeatAreSafeButAConflictingImmutableKeyFailsClosed() throws Exception {
        String sql = new ClassPathResource("db/changelog/changes/v1.181.0-investment-report-error-log.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        try (var conn = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TEMP TABLE api_error_log_operation (
                        source varchar(16), operation_key varchar(160), operation_label varchar(255) NOT NULL,
                        display_order smallint NOT NULL, PRIMARY KEY(source, operation_key))
                    """);
            stmt.execute(sql);
            stmt.execute(sql);
            try (var rs = stmt.executeQuery("SELECT * FROM api_error_log_operation")) {
                assertThat(rs.next()).isTrue();
                var expected = ApiErrorLogOperationCatalog.require("OPEN_API", "OPEN_SRPP_INVESTMENT_REPORTS", "SRPP 投資報告歸檔");
                assertThat(rs.getString("source")).isEqualTo(expected.source());
                assertThat(rs.getString("operation_key")).isEqualTo(expected.operationKey());
                assertThat(rs.getString("operation_label")).isEqualTo(expected.apiName());
                assertThat(rs.getInt("display_order")).isEqualTo(expected.displayOrder());
                assertThat(rs.next()).isFalse();
            }
            stmt.execute("UPDATE api_error_log_operation SET display_order = 1");
            assertThatThrownBy(() -> stmt.execute(sql))
                    .hasMessageContaining("OPEN_SRPP_INVESTMENT_REPORTS_OPERATION_CONFLICT");
        }
    }
}
