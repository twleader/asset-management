package com.steven.assets.repository;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Durable derived cache. Its SQL errors must never abort the producer's transaction. */
@Repository
public class SrppReportReservationProjectionRepository implements SrppReportReservationProjectionStore {
    private static final int QUERY_TIMEOUT_SECONDS = 2;
    private static final int CALLER_TIMEOUT_SECONDS = 3;
    private static final String UPSERT = """
            INSERT INTO srpp_report_reservation_projection
                (package_id,owner_user_id,metadata_sha256,projection_version,projection_jcs,projection_checksum)
            SELECT id,owner_user_id,?,?,?,? FROM srpp_report_calculation_package
            WHERE %s
            ON CONFLICT (package_id) DO UPDATE
            SET owner_user_id=EXCLUDED.owner_user_id, metadata_sha256=EXCLUDED.metadata_sha256,
                projection_version=EXCLUDED.projection_version, projection_jcs=EXCLUDED.projection_jcs,
                projection_checksum=EXCLUDED.projection_checksum
            WHERE srpp_report_reservation_projection.projection_version <= EXCLUDED.projection_version
                AND srpp_report_reservation_projection IS DISTINCT FROM EXCLUDED
            """.formatted(SrppReportRepository.RESERVATION_IDENTITY);
    private final DataSource dataSource;

    private final Semaphore workerSlot = new Semaphore(1);

    @FunctionalInterface
    private interface SqlOperation<T> {
        T run() throws SQLException;
    }

    public SrppReportReservationProjectionRepository(DataSource dataSource) {
        while (dataSource instanceof TransactionAwareDataSourceProxy proxy) {
            dataSource = proxy.getTargetDataSource();
        }
        this.dataSource = dataSource;
    }

    @Override
    public Optional<StoredProjection> find(long owner, UUID packageId, String metadataHash, int version) {
        return bounded(() -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = prepare(connection, """
                         SELECT projection_jcs,projection_checksum FROM srpp_report_reservation_projection
                         WHERE owner_user_id=? AND package_id=? AND metadata_sha256=? AND projection_version=?
                         """)) {
                statement.setLong(1, owner);
                statement.setObject(2, packageId);
                statement.setString(3, metadataHash);
                statement.setInt(4, version);
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(new StoredProjection(rows.getString(1), rows.getString(2))) : Optional.empty();
                }
            }
        });
    }

    @Override
    public void saveVerified(SourceIdentity source, String metadataHash, int version, StoredProjection projection) {
        bounded(() -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = prepare(connection, UPSERT)) {
                statement.setString(1, metadataHash);
                statement.setInt(2, version);
                statement.setString(3, projection.canonical());
                statement.setString(4, projection.checksum());
                Object[] identity = {source.owner(), source.packageId(), source.sharedCalculationId(), source.consumer(),
                        source.date(), source.slot(), source.policyHash(), source.swaggerHash(), source.calculatorVersion(),
                        source.consumerStateHash(), source.inputHash(), source.contentHash(), source.status(),
                        Timestamp.from(source.publishedAt())};
                for (int i = 0; i < identity.length; i++) {
                    statement.setObject(i + 5, identity[i]);
                }
                statement.executeUpdate();
            }
            return null;
        });
    }

    private <T> T bounded(SqlOperation<T> operation) {
        if (!workerSlot.tryAcquire()) {
            throw new Unavailable(new IllegalStateException("REPORT_PROJECTION_WORKER_BUSY"));
        }
        var outcome = new CompletableFuture<T>();
        Thread worker;
        try {
            worker = Thread.ofVirtual().name("srpp-reservation-projection").start(() -> run(operation, outcome));
        } catch (RuntimeException | Error failure) {
            workerSlot.release();
            throw failure;
        }
        try {
            return outcome.get(CALLER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new Unavailable(interrupted);
        } catch (TimeoutException timeout) {
            worker.interrupt();
            throw new Unavailable(timeout);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof SQLException || cause instanceof DataAccessException) {
                throw new Unavailable(cause);
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new Unavailable(cause);
        }
    }

    private <T> void run(SqlOperation<T> operation, CompletableFuture<T> outcome) {
        T value = null;
        Throwable failure = null;
        try {
            value = operation.run();
        } catch (SQLException | RuntimeException | Error caught) {
            failure = caught;
        } finally {
            // A timeout does not free the slot. Only the worker can release it after JDBC cleanup.
            workerSlot.release();
        }
        if (failure == null) {
            outcome.complete(value);
        } else {
            outcome.completeExceptionally(failure);
        }
    }

    private static PreparedStatement prepare(Connection connection, String sql) throws SQLException {
        // Obtain the raw pool connection, not one bound to the metadata cursor transaction.
        if (!connection.getAutoCommit()) {
            throw new SQLException("REPORT_PROJECTION_AUTOCOMMIT_REQUIRED");
        }
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            return statement;
        } catch (SQLException failure) {
            statement.close();
            throw failure;
        }
    }
}
