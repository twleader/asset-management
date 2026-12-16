package com.steven.assets.service;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.model.StockDividendHistory;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt;
import com.steven.assets.model.marketdata.UsPriceBasisReceipt.Source;
import com.steven.assets.repository.StockDividendHistoryRepository;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.repository.TwseIndexDailyHistoryRepository;
import com.steven.assets.repository.UsIndexDailyHistoryRepository;
import com.steven.assets.srpp.SrppJcs;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.steven.assets.service.UsCompletedPriceBasis.*;
import static com.steven.assets.service.UsPriceBasisTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class UsCompletedPriceBasisTest {
    private static final LocalDate DAY = LocalDate.parse("2026-12-11");
    private static final String CODE = "AVGO";
    private final ObjectNode root = body(CODE, DAY);
    private final Store store = new Store(root);
    private final Instant at = store.receipt.capturedAt();
    private final UsCompletedPriceBasis reader = new UsCompletedPriceBasis(store, CALENDAR);

    @Test void requiresStrictJsonExactIdentityHashAndCaptureAtOrBeforeCutoff() {
        var good = store.receipt;
        assertThat(reader.find(CODE, DAY, at).available()).isTrue();
        assertThat(reader.find(CODE, DAY, at.minusNanos(1)).reason()).isEqualTo(INVALID);
        assertThat(reader.find("WRONG", DAY, at).reason()).isEqualTo(INVALID);
        assertThat(reader.find(CODE, DAY.plusDays(1), at).reason()).isEqualTo(INVALID);
        store.receipt = new UsPriceBasisReceipt(good.hash(), good.body() + " ", good.attemptId(), at, "VERIFIED");
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        String nonCanonical = good.body() + " ";
        store.receipt = new UsPriceBasisReceipt(SrppJcs.sha256Hex(nonCanonical), nonCanonical, good.attemptId(), at, "VERIFIED");
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        store.receipt = new UsPriceBasisReceipt(good.hash(), good.body(), good.attemptId(), at.minusSeconds(1), "VERIFIED");
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        store.receipt = receipt(root.deepCopy().put("capturedAt", DAY + "T22:59:59Z"));
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        store.receipt = null;
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(MISSING);
    }

    @Test void verifiesActualRawDigestAndIdentityOfEveryBoundSource() {
        for (int index = 0; index < 3; index++) {
            var s = store.sources.get(index);
            store.sources.set(index, new Source(s.hash(), s.body(), s.attemptId(), s.symbol(), s.date(),
                    s.provider(), s.capturedAt(), "e".repeat(64), s.responseLength()));
            assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
            store.sources.set(index, new Source(s.hash(), s.body() + " ", s.attemptId(), s.symbol(), s.date(),
                    s.provider(), s.capturedAt(), s.responseSha256(), s.responseLength()));
            assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
            store.sources.set(index, s);
        }
        store.receipt = receipt(root.deepCopy().put("chartSnapshotSha256", "f".repeat(64)));
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        var swapped = root.deepCopy();
        swapped.putArray("officialCloseReceiptSha256").add(store.sources.get(1).hash()).add(store.sources.getFirst().hash());
        store.receipt = receipt(swapped);
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        store.receipt = receipt(root);
        store.sources.removeLast();
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
    }

    @Test void recomputingHashesDoesNotAuthorizeCrossAttemptFutureOrMismatchedReceipts() {
        var original = (ObjectNode) SrppJcs.parseStrict(store.sources.get(1).body());
        for (var tampered : List.of(
                original.deepCopy().put("attemptId", UUID.randomUUID().toString()),
                original.deepCopy().put("capturedAt", at.plusSeconds(1).toString()),
                original.deepCopy().put("capturedAt", DAY + "T22:59:59Z"),
                original.deepCopy().put("reason", "UNAVAILABLE"),
                original.deepCopy().put("currency", "CAD"),
                original.deepCopy().put("symbol", "OTHER"),
                original.deepCopy().put("completedDate", DAY.minusDays(1).toString()),
                original.deepCopy().put("provider", "FINMIND"),
                original.deepCopy().put("requestStart", DAY.toString()),
                original.deepCopy().put("url", "https://example.invalid/historical"),
                original.deepCopy().put("normalizedClose", "33.44"),
                original.deepCopy().put("sourceCloseText", "33.44"))) {
            replaceNasdaqReceipt(tampered);
            assertThat(reader.find(CODE, DAY, at.plusSeconds(5)).reason()).isEqualTo(INVALID);
        }
    }

    private void replaceNasdaqReceipt(ObjectNode metadata) {
        Source replacement = sourceRecord(metadata);
        store.sources.set(1, replacement);
        root.putArray("officialCloseReceiptSha256").add(store.sources.getFirst().hash()).add(replacement.hash());
        store.receipt = receipt(root);
    }

    @Test void acceptsDollarOrPlainNasdaqCloseAndOnlyValidThousandsSeparators() {
        var rows = root.path("rows");
        ((ObjectNode) rows.get(rows.size() - 1)).put("close", "1648.43").put("high", "1700");
        rebindSources(root.put("officialClose", "1648.43"));
        store.sources = sources(root);
        var original = (ObjectNode) SrppJcs.parseStrict(store.sources.get(1).body());
        for (String value : List.of("1648.43", "$1648.43", "1,648.43", "$1,648.43", "1648.425")) {
            replaceNasdaqReceipt(original.deepCopy().put("sourceCloseText", value));
            assertThat(reader.find(CODE, DAY, at).available()).as(value).isTrue();
        }
        for (String value : List.of("$1,64,8.43", "$,1648.43", "1648.424")) {
            replaceNasdaqReceipt(original.deepCopy().put("sourceCloseText", value));
            assertThat(reader.find(CODE, DAY, at).reason()).as(value).isEqualTo(INVALID);
        }
    }

    @Test void matchesEveryTradingDateIncludingExceptionalClosuresAndRejectsMissingOrInvalidBars() {
        var snapshot = reader.find(CODE, DAY, at).snapshot();
        assertThat(snapshot.rawRowsAsc().getFirst().getTradingDate()).isEqualTo(DAY.minusYears(2));
        assertThat(snapshot.rawRowsAsc()).extracting(r -> r.getTradingDate()).doesNotContain(LocalDate.parse("2025-01-09"));
        var noCalendar = new UsCompletedPriceBasis(store, (market, day) -> null);
        assertThat(noCalendar.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        var missing = root.deepCopy();
        ((ArrayNode) missing.path("rows")).remove(1);
        store.receipt = receipt(missing);
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        for (String field : List.of("date", "high", "volume", "close")) {
            var invalid = root.deepCopy();
            ((ObjectNode) invalid.path("rows").get(1)).put(field, switch (field) {
                case "date" -> "2025-01-09";
                case "high" -> "1";
                case "volume" -> "-1";
                default -> "101.001";
            });
            store.receipt = receipt(invalid);
            assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        }
        var wrongTail = root.deepCopy();
        var bars = wrongTail.path("rows");
        ((ObjectNode) bars.get(bars.size() - 1)).put("close", bars.get(bars.size() - 1).path("high").asText());
        store.receipt = receipt(wrongTail);
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        var firstDayCash = root.deepCopy();
        ((ObjectNode) firstDayCash.path("appliedCashEvents").get(0)).put("exDate", DAY.minusYears(2).toString());
        store.receipt = receipt(firstDayCash);
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
        store.receipt = receipt(root.deepCopy().put("verificationMaxDiff", "0.00000100001"));
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(INVALID);
    }

    @Test void canonicalRevisionOrDisappearanceCannotSilentlySwitchToLegacy() {
        var changed = root.deepCopy();
        ((ObjectNode) changed.path("appliedCashEvents").get(0)).put("cash", "5.000000000000000001");
        store.receipt = receipt(changed);
        assertThat(reader.find(CODE, DAY, at).reason()).isEqualTo(CONFLICT);
        store.receipt = receipt(root);
        store.dividends.clear();
        var result = reader.find(CODE, DAY, at);
        assertThat(result.reason()).isEqualTo(CONFLICT);
        assertThat(result.canUseLegacyWithoutEvents()).isFalse();
    }

    @Test void asmlUsesCanonicalCashOnlyWhenTheSameChartProvesEachDeclaredDifference() {
        for (String item : List.of("2025-07-29 1.856 1.847", "2026-02-10 1.9064 1.883",
                "2026-04-27 3.16845 3.177", "2026-07-28 2.15072 2.138")) {
            var fields = item.split(" ");
            var evidence = body("ASML", DAY);
            var event = (ObjectNode) evidence.at("/appliedCashEvents/0");
            event.put("exDate", fields[0]).put("cash", fields[1]).put("chartCash", fields[2]).put("chartSource", "YAHOO");
            var lookup = asml(evidence, fields[2]);
            assertThat(lookup.available()).isTrue();
            assertThat(lookup.snapshot().cashEvents()).singleElement().satisfies(result -> {
                assertThat(result.cash()).isEqualByComparingTo(fields[1]);
                assertThat(result.source()).isEqualTo("NASDAQ.stocks");
            });
            assertThat(asml(evidence, fields[2] + "0001").reason()).isEqualTo(INVALID);
            assertThat(asml(evidence, fields[1]).reason()).isEqualTo(INVALID);
            var old = evidence.deepCopy();
            ((ObjectNode) old.at("/appliedCashEvents/0")).remove(List.of("chartSource", "chartCash"));
            assertThat(asml(old, fields[2]).reason()).isEqualTo(INVALID);
            assertThat(asml(old, fields[1]).available()).isTrue();
            assertThat(asml(old, new BigDecimal(fields[1]).setScale(3, RoundingMode.HALF_UP).toPlainString())
                    .available()).isTrue();
        }
    }

    @Test void asmlDualEvidenceCannotMoveToAnotherSourceDateCashOrSymbol() {
        var evidence = body("ASML", DAY);
        var event = (ObjectNode) evidence.at("/appliedCashEvents/0");
        event.put("exDate", "2026-07-28").put("cash", "2.15072").put("chartSource", "YAHOO").put("chartCash", "2.138");
        for (var tampered : List.of(event.deepCopy().put("exDate", "2026-07-29"),
                event.deepCopy().put("source", "NASDAQ.etf"), event.deepCopy().put("cash", "2.15071"),
                event.deepCopy().put("chartSource", "OTHER"), event.deepCopy().put("chartCash", "2.139"))) {
            var changed = evidence.deepCopy();
            changed.putArray("appliedCashEvents").add(tampered);
            assertThat(asml(changed, "2.138").reason()).isEqualTo(INVALID);
        }
        var other = body("AVGO", DAY);
        other.set("appliedCashEvents", evidence.path("appliedCashEvents"));
        var avgo = new Store(other);
        assertThat(new UsCompletedPriceBasis(avgo, CALENDAR).find("AVGO", DAY, at).reason()).isEqualTo(INVALID);
        var missing = new Store(evidence);
        var asml = new UsCompletedPriceBasis(missing, CALENDAR);
        assertThat(asml.find("ASML", DAY, at).reason()).isEqualTo(INVALID);
        missing.chartBody = "{}";
        assertThat(asml.find("ASML", DAY, at).reason()).isEqualTo(INVALID);
    }

    private Lookup asml(ObjectNode root, String amount) {
        ObjectNode data = root.deepCopy();
        var saved = new Store(data);
        long epoch = LocalDate.parse(data.at("/appliedCashEvents/0/exDate").textValue())
                .atTime(9, 30).atZone(java.time.ZoneId.of("America/New_York")).toEpochSecond();
        saved.chartBody = """
                {"chart":{"error":null,"result":[{"meta":{"symbol":"ASML","currency":"USD",
                  "exchangeTimezoneName":"America/New_York","dataGranularity":"1d"},
                  "events":{"dividends":{"%d":{"date":%d,"amount":%s}}}}]}}
                """.formatted(epoch, epoch, amount);
        String digest = SrppJcs.sha256Hex(saved.chartBody);
        var meta = (ObjectNode) SrppJcs.parseStrict(saved.sources.get(2).body());
        var chart = sourceRecord(meta.put("responseSha256", digest));
        saved.sources.set(2, chart);
        saved.receipt = receipt(data.put("chartReceiptSha256", chart.hash()).put("chartSnapshotSha256", digest));
        return new UsCompletedPriceBasis(saved, CALENDAR).find("ASML", DAY, at);
    }

    @Test void onlyAbsentSourcesOrShortHistoriesCanUseTheSeparateNoEventPath() {
        for (var reason : List.of(MISSING, "US_CHART_CALENDAR_MISMATCH", "FINMIND_STATUS_402", "YAHOO_HTTP_429",
                "NASDAQ_NO_DATA", "NASDAQ_TRANSPORT_UNAVAILABLE", "FINMIND_COMPLETED_DATE_NOT_PUBLISHED")) {
            assertThat(new Lookup(null, reason).canUseLegacyWithoutEvents()).as(reason).isTrue();
        }
        for (var reason : List.of(INVALID, CONFLICT, "US_CASH_EVENT_MISMATCH", "US_CHART_EVENTS_INVALID",
                "US_NONCASH_ACTION_UNVERIFIED", "US_ADJCLOSE_RATIO_DRIFT", "US_CASH_EVENT_OUTSIDE_WINDOW",
                "US_CANONICAL_CASH_REVISION_CONFLICT", "US_OFFICIAL_CLOSE_UNVERIFIED", "UNRECOGNIZED_FAILURE")) {
            assertThat(new Lookup(null, reason).canUseLegacyWithoutEvents()).as(reason).isFalse();
        }
        assertThat(reader.find(CODE, DAY, at).canUseLegacyWithoutEvents()).isFalse();
    }

    @Test void validatedNoCashSnapshotNeverClaimsAnAdjustment() {
        root.putArray("appliedCashEvents");
        var snapshot = snapshot(root);
        var adjustment = new DistributionAdjustedPriceService().adjustVerifiedUs(snapshot);
        assertThat(adjustment.adjusted()).isFalse();
        assertThat(adjustment.appliedEventDates()).isEmpty();
        assertThat(adjustment.rowsDesc().getLast().getClosePrice()).isEqualByComparingTo("100");
    }

    @Test void seriesAndSummaryUseTheSameHashOhlcAndUnscaledVolume() {
        var prices = mock(StockPriceHistoryRepository.class);
        var dividends = mock(StockDividendHistoryRepository.class);
        var evidence = mock(UsCompletedPriceBasis.class);
        var qualified = snapshot(root);
        var alternate = snapshot(root.deepCopy().put("verificationMaxDiff", "0"));
        when(evidence.find(eq(CODE), eq(DAY), any())).thenReturn(new Lookup(qualified, null), new Lookup(qualified, null),
                new Lookup(alternate, null));
        var adjustments = new DistributionAdjustedPriceService();
        var completed = new SrppCompletedTechnicalService(prices, dividends, adjustments, evidence);
        var indicators = new TechnicalIndicatorService(prices, mock(PriceQueryService.class),
                mock(TwseIndexDailyHistoryRepository.class), mock(UsIndexDailyHistoryRepository.class));
        var summary = completed.read(MARKET, DAY, List.of(CODE)).symbols().getFirst();
        var raw = qualified.rawRowsAsc();
        var series = new SrppTechnicalSeriesService(completed, indicators).read(MARKET, CODE, DAY, raw.size());
        assertThat(series.summary()).isEqualTo(summary);
        assertThat(series.dailyBars()).hasSize(raw.size());
        assertThat(summary.sourceSha256()).hasSize(64);
        assertThat(completed.read(MARKET, DAY, List.of(CODE)).symbols().getFirst().sourceSha256())
                .isNotEqualTo(summary.sourceSha256());
        assertThat(summary.priceBasis()).isEqualTo("ADJUSTED_RECORDED_EVENTS");
        var ex = raw.get(raw.size() - 6);
        assertThat(summary.appliedEventDates()).containsExactly(ex.getTradingDate());
        var growth = BigDecimal.ONE.add(new BigDecimal("5").divide(ex.getClosePrice(), 12, RoundingMode.HALF_UP));
        var factor = BigDecimal.ONE.divide(growth, 12, RoundingMode.HALF_UP);
        for (int i = 0; i < raw.size(); i++) {
            var bar = raw.get(i);
            var out = series.dailyBars().get(i);
            var scale = bar.getTradingDate().isBefore(ex.getTradingDate()) ? factor : BigDecimal.ONE;
            assertThat(out.tradingDate()).isEqualTo(bar.getTradingDate());
            assertThat(out.closeSource()).isEqualTo("US_PRICE_BASIS_EVIDENCE:" + store.receipt.hash());
            assertThat(out.open()).isEqualByComparingTo(bar.getOpenPrice().multiply(scale).setScale(8, RoundingMode.HALF_UP));
            assertThat(out.high()).isEqualByComparingTo(bar.getHighPrice().multiply(scale).setScale(8, RoundingMode.HALF_UP));
            assertThat(out.low()).isEqualByComparingTo(bar.getLowPrice().multiply(scale).setScale(8, RoundingMode.HALF_UP));
            assertThat(out.close()).isEqualByComparingTo(bar.getClosePrice().multiply(scale).setScale(8, RoundingMode.HALF_UP));
            assertThat(out.volume()).isEqualTo(1000L + i).isEqualTo(out.rawVolume()).isEqualTo(bar.getVolume());
        }
        raw.getFirst().setClosePrice(BigDecimal.TEN);
        assertThat(qualified.rawRowsAsc().getFirst().getClosePrice()).isEqualByComparingTo("100");
        verifyNoInteractions(prices, dividends);
    }

    @Test void preservesExactGapsForConflictsAndCashAndOriginalNonDividendHistoriesInTheSameBatch() {
        var prices = mock(StockPriceHistoryRepository.class);
        var dividends = mock(StockDividendHistoryRepository.class);
        var evidence = mock(UsCompletedPriceBasis.class);
        var completed = new SrppCompletedTechnicalService(prices, dividends, new DistributionAdjustedPriceService(), evidence);
        var rows = snapshot(root).rawRowsAsc();
        var start = rows.getFirst().getTradingDate();
        List<String> codes = List.of("ASML", CODE, "CHANGED", "ANT", "RAW", "MISSING");
        for (String code : codes) {
            var reason = switch (code) {
                case "ASML" -> "US_CASH_EVENT_MISMATCH";
                case "CHANGED", "MISSING" -> CONFLICT;
                case "ANT" -> "US_CHART_CALENDAR_MISMATCH";
                default -> MISSING;
            };
            when(evidence.find(eq(code), eq(DAY), any())).thenReturn(new Lookup(null, reason));
            var history = switch (code) {
                case "ANT" -> rows.subList(rows.size() - 43, rows.size());
                case "MISSING" -> rows.subList(0, rows.size() - 1);
                default -> rows;
            };
            when(prices.findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(
                    code, MARKET, DAY.minusYears(2), DAY)).thenReturn(history);
            if (List.of("ASML", CODE).contains(code)) {
                var event = StockDividendHistory.builder().stockCode(code).market(MARKET).id(1L).sourceSnapshotId(1L)
                        .canonicalDate(DAY).resolutionStatus("RESOLVED").cashDividend(BigDecimal.ONE)
                        .stockDividend(BigDecimal.ZERO).build();
                when(dividends.findAdjustmentEvents(code, MARKET, start, DAY)).thenReturn(List.of(event));
            }
        }
        var batch = completed.read(MARKET, DAY, codes);
        assertThat(batch.coverage()).isEqualTo(new SrppCompletedTechnicalService.Coverage(6, 1, 1, 4));
        for (var failed : batch.symbols().subList(0, 3)) {
            assertThat(failed.historyStart()).isEqualTo(start);
            assertThat(failed.sampleCount()).isEqualTo(rows.size());
            assertThat(failed.missing()).containsExactly("DIVIDEND_HISTORY_UNVERIFIED", "US_DIVIDEND_PRICE_BASIS_UNVERIFIED");
            assertThat(failed.sourceSha256()).isNull();
            assertThat(failed.indicators()).isNull();
            var series = new SrppTechnicalSeriesService(completed, mock(TechnicalIndicatorService.class))
                    .read(MARKET, failed.stockCode(), DAY, 60);
            assertThat(series.summary()).isEqualTo(failed);
            assertThat(series.additionalIndicators()).isNull();
            assertThat(series.dailyBars()).isEmpty();
        }
        assertThat(batch.symbols().get(3).status()).isEqualTo("PARTIAL");
        assertThat(batch.symbols().get(3).sampleCount()).isEqualTo(43);
        assertThat(batch.symbols().get(4).priceBasis()).isEqualTo("RAW_NO_APPLIED_EVENT");
        assertThat(batch.symbols().getLast().missing()).containsExactly("AS_OF_BAR_MISSING");
        verify(dividends, never()).findAdjustmentEvents("CHANGED", MARKET, start, DAY);
        verify(dividends, never()).findAdjustmentEvents("ASML", MARKET, start, DAY);
    }
}
