package com.steven.assets.service.srpp.report;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/** Optional shared backing store for verified immutable reservation projections. */
public interface SrppReportReservationProjectionStore {
    record SourceIdentity(long owner, UUID packageId, UUID sharedCalculationId, String consumer,
                          LocalDate date, String slot, String policyHash, String swaggerHash,
                          String calculatorVersion, String consumerStateHash, String inputHash,
                          String contentHash, String status, Instant publishedAt) {}

    record StoredProjection(String canonical, String checksum) {}

    Optional<StoredProjection> find(long owner, UUID packageId, String metadataHash, int version);

    void saveVerified(SourceIdentity source, String metadataHash, int version, StoredProjection projection);

    /** A storage failure falls back to full verification of the authoritative source. */
    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super("REPORT_RESERVATION_PROJECTION_STORE_UNAVAILABLE", cause);
        }
    }
}
