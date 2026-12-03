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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static com.steven.assets.service.srpp.report.SrppReportFixtures.AUTHORITY;
import static com.steven.assets.service.srpp.report.SrppReportFixtures.DATE;
import static com.steven.assets.service.srpp.report.SrppReportFixtures.SWAGGER;
import static com.steven.assets.service.srpp.report.SrppReportFixtures.supported;
import static org.mockito.Mockito.*;

class SrppReportReservationStartupWarmupTest {
    private final MarketDataService calendar = mock(MarketDataService.class);
    private final SrppPolicyRegistryService registry = mock(SrppPolicyRegistryService.class);
    private final PublishedSwaggerIdentity swagger = mock(PublishedSwaggerIdentity.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final AssetSnapshotRepository snapshots = mock(AssetSnapshotRepository.class);
    private final SrppReportRepository reports = mock(SrppReportRepository.class);
    private final SrppReportReservationCapture reservations = mock(SrppReportReservationCapture.class);
    private final PlatformTransactionManager transaction = mock(PlatformTransactionManager.class);
    private final Scope scope = new Scope(7, DATE, "12:00", supported().bundleHash(), SWAGGER,
            SrppReportModuleCalculator.VERSION);

    @BeforeEach void setup() {
        when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.of(true));
        when(registry.find(scope.policy())).thenReturn(Optional.of(supported()));
        when(swagger.sha256()).thenReturn(Optional.of(SWAGGER));
        var active = mock(AppUser.class);
        when(active.getId()).thenReturn(7L);
        when(active.isActive()).thenReturn(true);
        when(users.findByStatus(AppUser.STATUS_ACTIVE)).thenReturn(List.of(active));
        when(snapshots.findDistinctOwnerUserIds()).thenReturn(List.of(7L, 8L));
        when(transaction.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test void existingExactNoonScopeWarmsOncePerProcessUnderOwnerLock() {
        when(reports.bothConsumersPublished(scope)).thenReturn(true);
        var startup = at(LocalTime.of(14,0));
        startup.warmPublishedNoonScopes();
        startup.warmPublishedNoonScopes();
        var order = inOrder(reports, reservations);
        order.verify(reports).bothConsumersPublished(scope);
        order.verify(reports).lockOwnerDate(7,DATE);
        order.verify(reports).bothConsumersPublished(scope);
        order.verify(reservations).readReportSource(7,DATE,"12:00",scope.policy());
        verifyNoMoreInteractions(reports,reservations);
        at(LocalTime.of(14,0)).warmPublishedNoonScopes();
        verify(reservations,times(2)).readReportSource(7,DATE,"12:00",scope.policy());
    }

    @Test void noWarmupBeforeCloseOrWithoutVerifiedOpenCalendar() {
        at(LocalTime.of(13,59)).warmPublishedNoonScopes();
        verifyNoInteractions(calendar,registry,swagger,users,snapshots,reports,reservations);
        when(calendar.isTwTradingDayCachedOnly(DATE)).thenReturn(Optional.empty());
        at(LocalTime.of(14,0)).warmPublishedNoonScopes();
        verifyNoInteractions(registry,swagger,users,snapshots,reports,reservations);
    }

    @Test void missingNoonScopeLeavesNormalProducerAsOnlyPath() {
        at(LocalTime.of(14,0)).warmPublishedNoonScopes();
        verify(reports).bothConsumersPublished(scope);
        verifyNoMoreInteractions(reports);
        verifyNoInteractions(reservations,transaction);
    }

    private SrppReportReservationStartupWarmup at(LocalTime time) {
        Clock clock = Clock.fixed(DATE.atTime(time).atZone(SrppTime.TW_ZONE).toInstant(),SrppTime.TW_ZONE);
        return new SrppReportReservationStartupWarmup(calendar,registry,swagger,AUTHORITY,users,snapshots,
                reports,reservations,transaction,clock);
    }
}
