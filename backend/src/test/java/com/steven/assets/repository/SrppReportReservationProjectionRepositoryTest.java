package com.steven.assets.repository;

import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.Unavailable;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.Mockito.*;

class SrppReportReservationProjectionRepositoryTest {
    @Test void blockedPoolCheckoutTimesOutCallerAndOccupiesOnlyWorkerUntilItReturns() throws Exception {
        var pool = mock(DataSource.class);
        var interruptSeen = new CountDownLatch(1);
        var releaseCheckout = new CountDownLatch(1);
        var checkoutDone = new CountDownLatch(1);
        when(pool.getConnection()).thenAnswer(invocation -> {
            try {
                // Model a JDBC driver or pool that does not immediately honor an interrupt.
                while (true) {
                    try {
                        releaseCheckout.await();
                        break;
                    } catch (InterruptedException ignored) {
                        interruptSeen.countDown();
                    }
                }
                throw new SQLException("test checkout stopped");
            } finally {
                checkoutDone.countDown();
            }
        });
        var store = new SrppReportReservationProjectionRepository(pool);
        var id = UUID.randomUUID();
        try {
            assertTimeout(Duration.ofSeconds(4), () ->
                    assertThatThrownBy(() -> store.find(1,id,"a".repeat(64),1))
                            .isInstanceOf(Unavailable.class).hasCauseInstanceOf(TimeoutException.class));
            assertThat(interruptSeen.await(1,TimeUnit.SECONDS)).isTrue();
            assertTimeout(Duration.ofSeconds(1), () ->
                    assertThatThrownBy(() -> store.find(1,id,"a".repeat(64),1))
                            .isInstanceOf(Unavailable.class)
                            .hasRootCauseMessage("REPORT_PROJECTION_WORKER_BUSY"));
            verify(pool,times(1)).getConnection();
        } finally {
            releaseCheckout.countDown();
        }
        assertThat(checkoutDone.await(1,TimeUnit.SECONDS)).isTrue();
    }
}
