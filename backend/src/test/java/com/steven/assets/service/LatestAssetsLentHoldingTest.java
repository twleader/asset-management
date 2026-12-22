package com.steven.assets.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.dto.AssetSnapshotDto.SnapshotDetailResponse;
import com.steven.assets.dto.AssetSnapshotDto.StockResponse;
import com.steven.assets.dto.LatestAssetsDto;
import com.steven.assets.model.AssetSnapshot;
import com.steven.assets.model.BrokerEntity;
import com.steven.assets.model.FubonLentHolding;
import com.steven.assets.repository.AssetSnapshotRepository;
import com.steven.assets.repository.BrokerRepository;
import com.steven.assets.repository.FubonLentHoldingRepository;
import com.steven.assets.service.StockPriceService.LiveAssetsResponse;
import com.steven.assets.service.StockPriceService.LiveStockItem;
import com.steven.assets.service.srpp.report.SrppReportAssetRevision;
import com.steven.assets.srpp.SrppAssetSnapshotIdentity;
import com.steven.assets.srpp.SrppSnapshotRevision;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class LatestAssetsLentHoldingTest {
    private static final LocalDate DATE = LocalDate.of(2026, 10, 1);
    private static final Instant AT = Instant.parse("2026-10-01T01:01:03Z");
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final AssetSnapshotRepository snapshots = mock(AssetSnapshotRepository.class);
    private final AssetService raw = mock(AssetService.class);
    private final StockPriceService prices = mock(StockPriceService.class);
    private final FubonLentHoldingRepository loans = mock(FubonLentHoldingRepository.class);
    private final BrokerRepository brokers = mock(BrokerRepository.class);
    private final LatestAssetsSnapshotService projection = new LatestAssetsSnapshotService(raw, loans, brokers);
    private final LatestAssetsService service = new LatestAssetsService(snapshots, projection, prices);
    private final AssetSnapshot entity = AssetSnapshot.builder().id(42L).ownerUserId(7L).snapshotDate(DATE).build();
    private final StockResponse cash = stock(101, 10, "200.00000", "9800.01");
    private final StockResponse emergency = stock(102, 11, "100", "4900");
    private final SnapshotDetailResponse snapshot = snapshot(cash, emergency);
    private final LiveStockItem current = price(101, "200", "50", "10000", "TARGET_SESSION_PRICE");
    private final LiveStockItem other = price(102, "100", "50", "5000", "TARGET_SESSION_PRICE");

    private static StockResponse stock(long id, long broker, String shares, String value) {
        return new StockResponse(id, "00865B", "合成短債", "台股", broker, broker == 10 ? "富邦證券" : "國泰證券",
                new BigDecimal(shares), new BigDecimal("9000"), new BigDecimal("9000"), new BigDecimal(value),
                new BigDecimal("800.01"), new BigDecimal("0.088890"), null, null, "TWD", null, "買", DATE, null, 1);
    }

    private static SnapshotDetailResponse snapshot(StockResponse... stocks) {
        return new SnapshotDetailResponse(42L, DATE, BigDecimal.ONE, new BigDecimal("1000"), BigDecimal.ZERO,
                BigDecimal.ZERO, new BigDecimal("14700.01"), new BigDecimal("18000"), new BigDecimal("15700.01"),
                null, null, null, List.of(), List.of(), List.of(stocks));
    }

    private static LiveStockItem price(long id, String shares, String price, String value, String source) {
        return new LiveStockItem("00865B", "合成短債", "台股", new BigDecimal(shares),
                price == null ? null : new BigDecimal(price), value == null ? null : new BigDecimal(value),
                false, DATE.toString(), null, null, null, "LIVE", id, "TEST", DATE.toString(), source, AT);
    }

    private static LiveAssetsResponse live(LiveStockItem... stocks) {
        var value = List.of(stocks).stream().map(LiveStockItem::liveValue).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new LiveAssetsResponse(42L, DATE.toString(), BigDecimal.ONE, new BigDecimal("1000"), BigDecimal.ZERO,
                value, value.add(new BigDecimal("1000")), List.of(stocks), true, false, false, AT.toString());
    }

    private FubonLentHolding confirm() {
        var loan = new FubonLentHolding(42L, 10L, "00865B");
        loan.replaceConfirmation(300, 200, 0, AT, 1, false);
        when(loans.findBySnapshotIdAndBrokerIdAndStockCode(42L, 10L, "00865B")).thenReturn(Optional.of(loan));
        when(brokers.findByCode("fubon")).thenReturn(Optional.of(BrokerEntity.builder()
                .id(10L).code("fubon").displayName("富邦證券").build()));
        return loan;
    }

    @Test
    void springWiresBothLatestReadsAndStaticFenceToOneProjectionWithoutChangingCashOrRepricingForTheFence()
            throws Exception {
        var loan = confirm();
        var live = live(other, current);
        when(snapshots.findLatestWithStocks()).thenReturn(Optional.of(entity));
        when(snapshots.findLatestWithStocksByOwnerUserId(7L)).thenReturn(Optional.of(entity));
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        when(raw.getSnapshotDetail(entity)).thenReturn(snapshot);
        when(prices.getLatestAssets(entity)).thenReturn(live);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AssetService.class, () -> raw);
            context.registerBean(StockPriceService.class, () -> prices);
            context.registerBean(AssetSnapshotRepository.class, () -> snapshots);
            context.registerBean(FubonLentHoldingRepository.class, () -> loans);
            context.registerBean(BrokerRepository.class, () -> brokers);
            context.registerBean(ObjectMapper.class, () -> JSON);
            context.register(LatestAssetsSnapshotService.class, LatestAssetsService.class, SrppReportAssetRevision.class);
            context.refresh();
            var latest = context.getBean(LatestAssetsService.class);
            var response = latest.getLatest();
            var captured = latest.getLatestForOwner(7L);
            assertThat(response.snapshot()).isEqualTo(captured.snapshot());
            assertThat(response.liveAssets()).isEqualTo(captured.liveAssets());
            assertThat(response.targetPriceComplete()).isTrue();

            var held = response.snapshot().stocks().getFirst();
            assertThat(held.cashShares()).isEqualTo(200L);
            assertThat(held.lentShares()).isEqualTo(300L);
            assertThat(held.shares()).isEqualByComparingTo("500");
            assertThat(held.currentValue()).isEqualByComparingTo("24500.03");
            assertThat(held).usingRecursiveComparison().ignoringFields("shares", "currentValue", "cashShares", "lentShares")
                    .isEqualTo(cash);
            assertThat(response.snapshot().stocks().getLast()).isSameAs(emergency);
            assertThat(response.snapshot().totalStockValue()).isEqualByComparingTo("29400.03");
            assertThat(response.snapshot().totalAssets()).isEqualByComparingTo("30400.03");
            var combined = response.liveAssets().stocks().getLast();
            assertThat(combined.shares()).isEqualByComparingTo("500");
            assertThat(combined.liveValue()).isEqualByComparingTo("25000");
            assertThat(combined.updatedAt()).isEqualTo(AT);
            assertThat(response.liveAssets().stocks().getFirst()).isSameAs(other);
            assertThat(response.liveAssets().liveStockValue()).isEqualByComparingTo("30000");
            assertThat(response.liveAssets().liveTotalAssets()).isEqualByComparingTo("31000");
            assertThat(cash.shares()).isEqualByComparingTo("200");
            assertThat(current.liveValue()).isEqualByComparingTo("10000");
            var wire = JSON.valueToTree(response);
            assertThat(wire.at("/snapshot/stocks/0/lentShares").isIntegralNumber()).isTrue();
            assertThat(wire.at("/snapshot/stocks/1").has("lentShares")).isFalse();
            assertThat(wire.at("/snapshot/stocks/1").has("cashShares")).isFalse();
            assertThat(JSON.treeToValue(wire, LatestAssetsDto.Response.class).snapshot().stocks().getFirst().cashShares())
                    .isEqualTo(200L);

            clearInvocations(prices);
            var fence = context.getBean(SrppReportAssetRevision.class);
            var frozen = SrppAssetSnapshotIdentity.normalize(wire.path("snapshot"));
            assertThat(fence.matches(7L, frozen)).isTrue();
            assertThat(fence.matches(7L, JSON.valueToTree(snapshot))).isFalse();
            assertThat(SrppSnapshotRevision.of(projection.getSnapshotDetail(entity)))
                    .isEqualTo(SrppSnapshotRevision.of(response.snapshot())).isNotEqualTo(SrppSnapshotRevision.of(snapshot));
            loan.replaceConfirmation(100, 200, 0, AT, 2, false);
            assertThat(fence.matches(7L, frozen)).isFalse();
            verifyNoInteractions(prices);
            verify(loans, never()).save(any());
            verify(snapshots, never()).save(any());
        }
    }

    @Test
    void latestAndExplicitOwnerNeverBorrowAnotherSnapshotOrBroker() {
        when(snapshots.findLatestWithStocksByOwnerUserId(8L)).thenReturn(Optional.of(entity));
        assertThatThrownBy(() -> service.getLatestForOwner(8L)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(raw, prices, loans, brokers);
        when(raw.getSnapshotDetail(43L)).thenReturn(snapshot);
        assertThatThrownBy(() -> projection.getSnapshotDetail(43L)).hasMessageContaining("核對");
        verifyNoInteractions(loans, brokers);
    }

    @Test
    void missingOrClearedLoanLeavesOriginalObjects() {
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        when(brokers.findByCode("fubon")).thenReturn(Optional.of(BrokerEntity.builder()
                .id(10L).code("fubon").displayName("富邦證券").build()));
        var cleared = new FubonLentHolding(42L, 10L, "00865B");
        cleared.replaceConfirmation(0, 111, 0, AT, 1, true);
        when(loans.findBySnapshotIdAndBrokerIdAndStockCode(42L, 10L, "00865B")).thenReturn(Optional.empty(), Optional.of(cleared));
        var live = live(current, other);
        assertThat(projection.getSnapshotDetail(42L)).isSameAs(snapshot);
        assertThat(projection.getSnapshotDetail(42L)).isSameAs(snapshot);
        assertThat(LatestAssetsSnapshotService.projectLive(snapshot, live)).isSameAs(live);
    }

    @Test
    void sharesStillInsideCashAreAddedOnlyForTheDeductedPart() {
        var loan = confirm();
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        var live = live(current, other);

        // 出借全數仍含於現股時維持原列。
        loan.replaceConfirmation(200, 200, 200, AT, 2, false);
        assertThat(projection.getSnapshotDetail(42L)).isSameAs(snapshot);
        assertThat(LatestAssetsSnapshotService.projectLive(snapshot, live)).isSameAs(live);
        var split = snapshot(stock(101, 10, "150", "7350"), stock(103, 10, "50", "2450"), emergency);
        when(raw.getSnapshotDetail(42L)).thenReturn(split);
        assertThat(projection.getSnapshotDetail(42L)).isSameAs(split);
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);

        // 部分已扣除，只加已扣除的 100 股。
        loan.replaceConfirmation(300, 200, 200, AT, 3, false);
        assertHeld(200, 100, "300");
        // 現股扣除待扣的 150 股後，出借全數計入。
        loan.replaceConfirmation(300, 350, 150, AT, 4, false);
        assertHeld(200, 300, "500");
        // 只扣除一部分無法確定歸屬。
        loan.replaceConfirmation(300, 400, 300, AT, 5, false);
        rejected();
    }

    private void assertHeld(long cashShares, long lentShares, String total) {
        var held = projection.getSnapshotDetail(42L).stocks().getFirst();
        assertThat(held.cashShares()).isEqualTo(cashShares);
        assertThat(held.lentShares()).isEqualTo(lentShares);
        assertThat(held.shares()).isEqualByComparingTo(total);
    }

    @Test
    void otherBrokerLoansNeverEnterTheProjection() {
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        when(brokers.findByCode("fubon")).thenReturn(Optional.of(BrokerEntity.builder()
                .id(10L).code("fubon").displayName("富邦證券").build()));
        var cathay = new FubonLentHolding(42L, 11L, "00865B");
        cathay.replaceConfirmation(300, 100, 0, AT, 1, false);
        when(loans.findBySnapshotIdAndBrokerIdAndStockCode(42L, 11L, "00865B")).thenReturn(Optional.of(cathay));
        assertThat(projection.getSnapshotDetail(42L)).isSameAs(snapshot);
        verify(loans, never()).findBySnapshotIdAndBrokerIdAndStockCode(42L, 11L, "00865B");
    }

    @Test
    void fallbackUsesTheProjectedSnapshotAndKeepsItsSourceAndRounding() {
        confirm();
        when(snapshots.findLatestWithStocks()).thenReturn(Optional.of(entity));
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        when(prices.getLatestAssets(entity)).thenReturn(live(price(101, "200", null, "9800.01", "SNAPSHOT_VALUE"), other));
        var response = service.getLatest();
        assertThat(response.targetPriceComplete()).isFalse();
        assertThat(response.liveAssets().stocks().getFirst().valuationSource()).isEqualTo("SNAPSHOT_VALUE");
        assertThat(response.liveAssets().stocks().getFirst().liveValue()).isEqualByComparingTo("24500.03");
        assertThat(response.liveAssets().liveTotalAssets()).isEqualByComparingTo("30500.03");
        var previous = price(101, "200", "50.001", "10000", "PREVIOUS_SESSION_PRICE");
        var projected = LatestAssetsSnapshotService.projectLive(response.snapshot(), live(previous, other));
        assertThat(projected.stocks().getFirst().liveValue()).isEqualByComparingTo("25001");
        assertThat(projected.stocks().getFirst().valuationSource()).isEqualTo("PREVIOUS_SESSION_PRICE");
    }

    @Test
    void invalidConfirmationFailsClosedEvenWhenCashHasReturnedToItsOriginalQuantity() {
        var loan = confirm();
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        loan.replaceConfirmation(300, 200, 0, AT, 2, true);
        rejected();
        loan.replaceConfirmation(300, 199, 0, AT, 3, false);
        rejected();
        loan.replaceConfirmation(300, 200, 0, null, 4, false);
        rejected();
        loan.replaceConfirmation(300, 200, 0, Instant.MAX, 5, false);
        rejected();
        loan.replaceConfirmation(300, 200, 0, AT, 0, false);
        rejected();
        for (var wrong : List.of(new FubonLentHolding(99L, 10L, "00865B"),
                new FubonLentHolding(42L, 10L, "OTHER"), new FubonLentHolding(42L, 11L, "00865B"))) {
            wrong.replaceConfirmation(300, 200, 0, AT, 1, false);
            when(loans.findBySnapshotIdAndBrokerIdAndStockCode(42L, 10L, "00865B")).thenReturn(Optional.of(wrong));
            rejected();
        }
    }

    @Test
    void missingAmbiguousOrUnvaluedCashNeverProducesACompleteTotal() {
        var loan = confirm();
        for (var invalid : List.of(snapshot(emergency), snapshot(cash, cash), snapshot(stock(101, 10, "0", "98")),
                snapshot(stock(101, 10, "200.1", "98")), snapshot(stock(101, 10, "200", "0")))) {
            when(raw.getSnapshotDetail(42L)).thenReturn(invalid);
            rejected();
        }
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        when(brokers.findByCode("fubon")).thenReturn(Optional.empty());
        when(loans.findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(42L)).thenReturn(List.of(loan));
        rejected();
    }

    private void rejected() {
        assertThatThrownBy(() -> projection.getSnapshotDetail(42L)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("核對富邦證券 00865B");
    }

    @Test
    void missingDuplicatedInconsistentOrUnsupportedLiveRowFailsClosed() {
        confirm();
        when(raw.getSnapshotDetail(42L)).thenReturn(snapshot);
        var held = projection.getSnapshotDetail(42L);
        for (var invalid : List.of(live(other), live(current, current),
                live(price(101, "201", "50", "10050", "TARGET_SESSION_PRICE")),
                live(price(101, "200", "50", "9999", "TARGET_SESSION_PRICE")),
                live(price(101, "200", null, "10000", "TARGET_SESSION_PRICE")),
                live(price(101, "200", null, "9999", "SNAPSHOT_VALUE")),
                live(price(101, "200", "0", "10000", "TARGET_SESSION_PRICE")),
                live(price(101, "200", "50", "10000", "MISSING_SOURCE")))) {
            assertThatThrownBy(() -> LatestAssetsSnapshotService.projectLive(held, invalid))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("核對富邦證券 00865B");
        }
    }
}
