package com.steven.assets.service;

import com.steven.assets.repository.AssetSnapshotRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * SnapshotDateRollScheduler 單元測試（Requirement 35 / Task 174）
 * 覆蓋：逐 owner 呼叫、單一 owner 失敗不中斷其他 owner、無 owner 時不呼叫、
 * 需推進日期時先查市場資料再寫入（Task 727）。
 */
@ExtendWith(MockitoExtension.class)
class SnapshotDateRollSchedulerTest {

    @Mock AssetSnapshotRepository snapshotRepo;
    @Mock AssetService assetService;
    @Mock SnapshotRollMarketDataResolver marketDataResolver;

    @InjectMocks SnapshotDateRollScheduler scheduler;

    @Test
    void scheduledRoll_逐owner各自呼叫roll() {
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of(1L, 2L, 3L));
        when(assetService.rollLatestSnapshotToTodayForOwner(anyLong(), any(LocalDate.class)))
                .thenReturn(true);

        scheduler.scheduledRoll();

        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(1L), any(LocalDate.class));
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(2L), any(LocalDate.class));
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(3L), any(LocalDate.class));
    }

    @Test
    void scheduledRoll_單一owner失敗不中斷其他owner() {
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of(1L, 2L, 3L));
        when(assetService.rollLatestSnapshotToTodayForOwner(eq(1L), any(LocalDate.class)))
                .thenReturn(true);
        when(assetService.rollLatestSnapshotToTodayForOwner(eq(2L), any(LocalDate.class)))
                .thenThrow(new RuntimeException("模擬 DB 錯誤"));
        when(assetService.rollLatestSnapshotToTodayForOwner(eq(3L), any(LocalDate.class)))
                .thenReturn(true);

        assertThatCode(() -> scheduler.scheduledRoll()).doesNotThrowAnyException();

        // owner 2 丟例外後，owner 3 仍被處理
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(1L), any(LocalDate.class));
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(2L), any(LocalDate.class));
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(3L), any(LocalDate.class));
    }

    @Test
    void scheduledRoll_無owner時不呼叫roll() {
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of());

        scheduler.scheduledRoll();

        verify(assetService, never()).rollLatestSnapshotToTodayForOwner(anyLong(), any(LocalDate.class));
    }

    @Test
    void scheduledRoll_需推進時先查市場資料再寫入() {
        Set<SnapshotRollMarketData.Key> holdings = Set.of(new SnapshotRollMarketData.Key("台股", "0050"));
        SnapshotRollMarketData data = new SnapshotRollMarketData(new BigDecimal("33.08"), Map.of(), Map.of());
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of(1L));
        when(assetService.findHoldingsDueForRoll(eq(1L), any())).thenReturn(Optional.of(holdings));
        when(marketDataResolver.resolve(eq(holdings), any())).thenReturn(data);

        scheduler.scheduledRoll();

        InOrder order = inOrder(assetService, marketDataResolver);
        order.verify(assetService).findHoldingsDueForRoll(eq(1L), any());
        order.verify(marketDataResolver).resolve(eq(holdings), any());
        order.verify(assetService).rollLatestSnapshotToTodayForOwner(eq(1L), any(), same(data));
        verify(assetService, never()).rollLatestSnapshotToTodayForOwner(anyLong(), any());
    }

    @Test
    void scheduledRoll_不需推進時不查市場資料但仍結清在途款() {
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of(1L));
        when(assetService.findHoldingsDueForRoll(eq(1L), any())).thenReturn(Optional.empty());

        scheduler.scheduledRoll();

        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(1L), any());
        verifyNoInteractions(marketDataResolver);
    }

    @Test
    void scheduledRoll_單一owner查詢失敗不影響其他owner() {
        SnapshotRollMarketData empty = SnapshotRollMarketData.empty();
        when(snapshotRepo.findDistinctOwnerUserIds()).thenReturn(List.of(1L, 2L));
        when(assetService.findHoldingsDueForRoll(eq(1L), any())).thenThrow(new RuntimeException("模擬 DB 錯誤"));
        when(assetService.findHoldingsDueForRoll(eq(2L), any())).thenReturn(Optional.of(Set.of()));
        when(marketDataResolver.resolve(eq(Set.of()), any())).thenReturn(empty);

        assertThatCode(() -> scheduler.scheduledRoll()).doesNotThrowAnyException();

        // 空資料仍須推進日期
        verify(assetService).rollLatestSnapshotToTodayForOwner(eq(2L), any(), same(empty));
        verify(assetService, never()).rollLatestSnapshotToTodayForOwner(eq(1L), any());
    }
}
