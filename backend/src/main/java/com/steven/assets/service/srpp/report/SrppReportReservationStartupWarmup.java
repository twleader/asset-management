package com.steven.assets.service.srpp.report;

import com.steven.assets.model.AppUser;
import com.steven.assets.repository.AppUserRepository;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.SrppReportRepository;
import com.steven.assets.repository.SrppReportRepository.Scope;
import com.steven.assets.service.MarketDataService;
import com.steven.assets.service.srpp.PublishedSwaggerIdentity;
import com.steven.assets.srpp.SrppPolicyRegistryService;
import com.steven.assets.srpp.SrppTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Warms an already-published noon scope after close, without capturing or publishing another report. */
@Component
public class SrppReportReservationStartupWarmup {
    private static final Logger LOG = LoggerFactory.getLogger(SrppReportReservationStartupWarmup.class);

    private final MarketDataService calendar;
    private final SrppPolicyRegistryService registry;
    private final PublishedSwaggerIdentity swagger;
    private final SrppReportAuthority authority;
    private final AppUserRepository users;
    private final AssetSnapshotRepository snapshots;
    private final SrppReportRepository reports;
    private final SrppReportReservationCapture reservations;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final AtomicBoolean started = new AtomicBoolean();

    @Autowired
    public SrppReportReservationStartupWarmup(MarketDataService calendar, SrppPolicyRegistryService registry,
            PublishedSwaggerIdentity swagger, SrppReportAuthority authority, AppUserRepository users,
            AssetSnapshotRepository snapshots, SrppReportRepository reports,
            SrppReportReservationCapture reservations, PlatformTransactionManager transactionManager) {
        this(calendar,registry,swagger,authority,users,snapshots,reports,reservations,transactionManager,
                Clock.system(SrppTime.TW_ZONE));
    }

    SrppReportReservationStartupWarmup(MarketDataService calendar, SrppPolicyRegistryService registry,
            PublishedSwaggerIdentity swagger, SrppReportAuthority authority, AppUserRepository users,
            AssetSnapshotRepository snapshots, SrppReportRepository reports,
            SrppReportReservationCapture reservations, PlatformTransactionManager transactionManager, Clock clock) {
        this.calendar = calendar;
        this.registry = registry;
        this.swagger = swagger;
        this.authority = authority;
        this.users = users;
        this.snapshots = snapshots;
        this.reports = reports;
        this.reservations = reservations;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Order(Ordered.LOWEST_PRECEDENCE - 1)
    @EventListener(ApplicationReadyEvent.class)
    public void warmPublishedNoonScopes() {
        if (!started.compareAndSet(false,true)) {
            return;
        }
        try {
            warmAfterClose();
        } catch (RuntimeException failure) {
            LOG.warn("SRPP reservation startup warmup skipped reason={}",failure.getClass().getSimpleName());
        }
    }

    private void warmAfterClose() {
        var now = ZonedDateTime.now(clock.withZone(SrppTime.TW_ZONE));
        if (now.toLocalTime().isBefore(LocalTime.of(14,0))
                || !Optional.of(true).equals(calendar.isTwTradingDayCachedOnly(now.toLocalDate()))) {
            return;
        }
        var swaggerHash = swagger.sha256();
        var supported = registry.find(authority.decision().policy().bundleHash()).filter(authority::matches);
        if (swaggerHash.isEmpty() || supported.isEmpty()) {
            return;
        }
        var active = users.findByStatus(AppUser.STATUS_ACTIVE).stream().filter(AppUser::isActive)
                .map(AppUser::getId).collect(Collectors.toSet());
        for (long owner : snapshots.findDistinctOwnerUserIds().stream().filter(active::contains).sorted().toList()) {
            var scope = new Scope(owner,now.toLocalDate(),"12:00",supported.get().bundleHash(),swaggerHash.get(),
                    SrppReportModuleCalculator.VERSION);
            try {
                if (reports.bothConsumersPublished(scope)) {
                    transaction.executeWithoutResult(tx -> {
                        reports.lockOwnerDate(scope.owner(),scope.date());
                        if (reports.bothConsumersPublished(scope)) {
                            long start = System.nanoTime();
                            reservations.readReportSource(scope.owner(),scope.date(),scope.slot(),scope.policy());
                            LOG.info("SRPP reservation startup warmup completed owner={} date={} slot={} elapsedMs={}",
                                    scope.owner(),scope.date(),scope.slot(),
                                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
                        }
                    });
                }
            } catch (RuntimeException failure) {
                LOG.warn("SRPP reservation startup warmup skipped owner={} reason={}",owner,
                        failure instanceof SrppReportProblem problem ? problem.code() : failure.getClass().getSimpleName());
            }
        }
    }
}
