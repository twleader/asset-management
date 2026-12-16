package com.steven.assets.externalmaterials.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UsPriceBasisProofTest {
    private static final LocalDate START = LocalDate.parse("2026-12-01");
    private static final LocalDate END = LocalDate.parse("2026-12-02");
    private static final List<LocalDate> SESSIONS = List.of(START, END);
    private static final BigDecimal CLOSE = new BigDecimal("101.00");
    private static final List<UsPriceBasisProof.CashEvent> CASH = List.of(
            new UsPriceBasisProof.CashEvent(END, BigDecimal.ONE, "CANONICAL_TEST"));

    @Test
    void validatesOneCashEventWithoutAlteringRawPricesOrVolume() {
        var result = UsPriceBasisProof.chart(chart(), "AVGO", SESSIONS, CLOSE, CASH);
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rows().getFirst().close()).isEqualByComparingTo("100.00");
        assertThat(result.rows().getLast().close()).isEqualByComparingTo(CLOSE);
        assertThat(result.rows().getFirst().volume()).isEqualTo(9007199254740993L);
        assertThat(result.maxDifference()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void distinguishesAnExplicitNullCompletedCloseFromOtherInvalidHistory() {
        String valid = chart().toString();
        for (String missing : List.of(valid.replace("[100,101]", "[100,null]"),
                valid.replace("[99,101]", "[99,null]"))) {
            assertThatThrownBy(() -> UsPriceBasisProof.chart(json(missing), "AVGO", SESSIONS, CLOSE, CASH))
                    .hasMessage("US_CHART_COMPLETED_CLOSE_MISSING");
        }
        for (String malformed : List.of(valid.replace("[100,101]", "[null,101]"),
                valid.replace("[99,101]", "[99,0]"))) {
            assertThatThrownBy(() -> UsPriceBasisProof.chart(json(malformed), "AVGO", SESSIONS, CLOSE, CASH))
                    .hasMessage("US_PRICE_BASIS_NUMBER_INVALID");
        }
    }

    @Test
    void rejectsRealDateMismatchEvenWhenBarCountMatches() {
        assertThatThrownBy(() -> UsPriceBasisProof.chart(
                chart(), "AVGO", List.of(START.minusDays(1), END), CLOSE, CASH))
                .hasMessage("US_CHART_CALENDAR_MISMATCH");
    }

    @Test
    void rejectsMissingCanonicalCashMismatchAndOfficialTail() {
        assertThatThrownBy(() -> UsPriceBasisProof.chart(chart(), "AVGO", SESSIONS, CLOSE, List.of()))
                .hasMessage("US_CASH_EVENT_MISMATCH");
        assertThatThrownBy(() -> UsPriceBasisProof.chart(chart(), "AVGO", SESSIONS, CLOSE.add(BigDecimal.ONE), CASH))
                .hasMessage("US_OFFICIAL_CLOSE_UNVERIFIED");
    }

    @Test
    void rejectsAdjustmentOutsideToleranceAndSplits() {
        ObjectNode altered = chart();
        ((ObjectNode) altered.path("chart").path("result").path(0).path("indicators").path("adjclose").path(0))
                .putArray("adjclose").add(new BigDecimal("98.9998")).add(101);
        assertThatThrownBy(() -> UsPriceBasisProof.chart(altered, "AVGO", SESSIONS, CLOSE, CASH))
                .hasMessage("US_ADJCLOSE_RATIO_DRIFT");
        ObjectNode split = chart();
        ((ObjectNode) split.path("chart").path("result").path(0).path("events"))
                .putObject("splits").putObject("1");
        assertThatThrownBy(() -> UsPriceBasisProof.chart(split, "AVGO", SESSIONS, CLOSE, CASH))
                .hasMessage("US_NONCASH_ACTION_UNVERIFIED");
    }

    @Test
    void exactClosingsIgnoreAdjacentRowsAndNormalizeOnlyPrice() {
        var finmind = json("""
                {"status":200,"data":[{"date":"2026-12-02","stock_id":"AVGO","Close":340.3599853515625},
                                      {"date":"2026-12-03","stock_id":"AVGO","Close":344}]}
                """);
        var cash = UsPriceBasisProof.finmindClose(finmind, "AVGO", END);
        var nasdaq = UsPriceBasisProof.nasdaqClose(json("""
                {"status":{"rCode":200},"data":{"symbol":"AVGO","tradesTable":{"rows":[
                    {"date":"12/03/2026","close":"$344.00"},
                    {"date":"12/02/2026","close":"$340.36"}
                ]}}}
                """), "AVGO", END);
        assertThat(cash.sourceCloseText()).isEqualTo("340.3599853515625");
        assertThat(cash.normalizedClose()).isEqualByComparingTo("340.36");
        assertThat(nasdaq.normalizedClose()).isEqualByComparingTo(cash.normalizedClose());
        assertThatThrownBy(() -> UsPriceBasisProof.finmindClose(finmind, "GOOGL", END))
                .hasMessage("FINMIND_SYMBOL_MISMATCH");
        assertThatThrownBy(() -> UsPriceBasisProof.finmindClose(finmind, "AVGO", START))
                .hasMessage("FINMIND_COMPLETED_DATE_NOT_PUBLISHED");
    }

    @Test
    void validatesYahooRatioAtPublishedPrecisionAndKeepsIssuerAmount() {
        verifyPrecision("0.4084", "0.408", "99.592");
        verifyPrecision("1.8226", "1.823", "98.177");
        verifyPrecision("1.8226", "1.8226", "98.1774");
        assertThatThrownBy(() -> verifyPrecision("1.8226", "1.822", "98.178"))
                .hasMessage("US_CASH_EVENT_MISMATCH");
        assertThatThrownBy(() -> verifyPrecision("1.8226", "1.8227", "98.1773"))
                .hasMessage("US_CASH_EVENT_MISMATCH");
        assertThatThrownBy(() -> verifyPrecision("1.856", "1.847", "98.153"))
                .hasMessage("US_CASH_EVENT_MISMATCH");
        assertThatThrownBy(() -> verifyPrecision("0.4084", "0.408", "99.5916"))
                .hasMessage("US_ADJCLOSE_RATIO_DRIFT");
    }

    private static void verifyPrecision(String canonical, String yahoo, String priorAdjusted) {
        var input = json(chart().toString().replace("\"amount\":1", "\"amount\":" + yahoo)
                .replace("[99,101]", "[" + priorAdjusted + ",101]"));
        var event = new UsPriceBasisProof.CashEvent(END, new BigDecimal(canonical), "VANGUARD_ISSUER");
        var result = UsPriceBasisProof.chart(input, "AVGO", SESSIONS, CLOSE, List.of(event));
        assertThat(event.cash()).isEqualByComparingTo(canonical);
        assertThat(result.maxDifference()).isEqualByComparingTo("0");
    }

    @Test
    void onlyTheFourAsmlPairsCanUseChartSpecificCashAndNormalMatchesRemainUnmarked() {
        for (String item : List.of("2025-07-29 1.856 1.847", "2026-02-10 1.9064 1.883",
                "2026-04-27 3.16845 3.177", "2026-07-28 2.15072 2.138")) {
            String[] fields = item.split(" ");
            var day = LocalDate.parse(fields[0]);
            var canonical = new BigDecimal(fields[1]);
            var observed = new BigDecimal(fields[2]);
            var proof = replay("ASML", day, "NASDAQ.stocks", canonical, observed, observed);
            assertThat(proof.cashDifferences()).isEqualTo(Map.of(day, observed));
            assertThat(proof.maxDifference()).isEqualByComparingTo("0");
            assertThat(replay("ASML", day, "NASDAQ.stocks", canonical, canonical, canonical)
                    .cashDifferences()).isEmpty();
            for (String symbol : List.of("AVGO", "MRVL")) {
                assertThatThrownBy(() -> replay(symbol, day, "NASDAQ.stocks", canonical, observed, observed))
                        .hasMessage("US_CASH_EVENT_MISMATCH");
            }
            assertThatThrownBy(() -> replay("ASML", day.plusDays(1), "NASDAQ.stocks", canonical, observed, observed))
                    .hasMessage("US_CASH_EVENT_MISMATCH");
            assertThatThrownBy(() -> replay("ASML", day, "NASDAQ.etf", canonical, observed, observed))
                    .hasMessage("US_CASH_EVENT_MISMATCH");
            var tiny = new BigDecimal("0.0000001");
            assertThatThrownBy(() -> replay("ASML", day, "NASDAQ.stocks", canonical.add(tiny), observed, observed))
                    .hasMessage("US_CASH_EVENT_MISMATCH");
            assertThatThrownBy(() -> replay("ASML", day, "NASDAQ.stocks", canonical, observed.add(tiny), observed))
                    .hasMessage("US_CASH_EVENT_MISMATCH");
            assertThatThrownBy(() -> replay("ASML", day, "NASDAQ.stocks", canonical, observed, canonical))
                    .hasMessage("US_ADJCLOSE_RATIO_DRIFT");
        }
    }

    private static UsPriceBasisProof.ChartProof replay(String symbol, LocalDate day, String source,
                                                       BigDecimal cash, BigDecimal observed, BigDecimal adjustment) {
        var prior = day.minusDays(day.getDayOfWeek() == java.time.DayOfWeek.MONDAY ? 3 : 1);
        var input = json(chart().toString().replace("AVGO", symbol)
                .replace(epoch(START), epoch(prior)).replace(epoch(END), epoch(day))
                .replace("\"amount\":1", "\"amount\":" + observed)
                .replace("[99,101]", "[" + BigDecimal.valueOf(100).subtract(adjustment) + ",101]"));
        var event = new UsPriceBasisProof.CashEvent(day, cash, source);
        return UsPriceBasisProof.chart(input, symbol, List.of(prior, day), CLOSE, List.of(event));
    }

    private static String epoch(LocalDate day) {
        return Long.toString(day.atStartOfDay(UsPriceBasisProof.NY).toEpochSecond());
    }

    @Test
    void nasdaqAcceptsBareAndDollarDecimalsButRejectsBadGroupsAndDuplicates() {
        var sample = """
                {"status":{"rCode":200},"data":{"symbol":"AVGO","tradesTable":{"rows":[
                 {"date":"12/02/2026","close":%s}]}}}
                """;
        for (String raw : List.of("1648.425", "\"1648.425\"", "\"1,648.425\"", "\"$1,648.425\"")) {
            var close = UsPriceBasisProof.nasdaqClose(json(sample.formatted(raw)), "AVGO", END);
            assertThat(close.normalizedClose()).isEqualByComparingTo("1648.43");
        }
        for (String raw : List.of("\"$1,6,48\"", "\"$1,64.21\"", "\"$--\"", "\"123.4x\"")) {
            assertThatThrownBy(() -> UsPriceBasisProof.nasdaqClose(json(sample.formatted(raw)), "AVGO", END))
                    .hasMessage("NASDAQ_CLOSE_INVALID");
        }
        var input = json(sample.formatted("45"));
        var rows = (com.fasterxml.jackson.databind.node.ArrayNode) input.at("/data/tradesTable/rows");
        rows.add(rows.get(0).deepCopy());
        assertThatThrownBy(() -> UsPriceBasisProof.nasdaqClose(input, "AVGO", END))
                .hasMessage("NASDAQ_DUPLICATE_COMPLETED_DATE");
        assertThatThrownBy(() -> UsPriceBasisProof.nasdaqClose(input, "VT", END))
                .hasMessage("NASDAQ_SYMBOL_MISMATCH");
        assertThatThrownBy(() -> UsPriceBasisProof.nasdaqClose(json(sample.formatted("10")), "AVGO", START))
                .hasMessage("NASDAQ_NO_DATA");
    }

    @Test
    void invalidCalendarFieldsOtherActionsAndNullBarsAreRejected() {
        var valid = chart().toString();
        String day = Long.toString(END.atStartOfDay(UsPriceBasisProof.NY).toEpochSecond());
        String previous = Long.toString(START.atStartOfDay(UsPriceBasisProof.NY).toEpochSecond());
        for (String invalid : List.of(valid.replace("USD", "CAD"), valid.replace("AVGO", "GOOGL"),
                valid.replace("1d", "5m"), valid.replace("America/New_York", "Asia/Taipei"),
                valid.replace("[100,100]", "[0,100]"), valid.replace("9007199254740993", "null"),
                valid.replace("9007199254740993", "-1"), valid.replace("[102,102]", "[102,100]"),
                valid.replace("\"dividends\":", "\"capitalGains\":{\"item\":{}},\"dividends\":"),
                valid.replace("[" + previous + "," + day + "]", "[" + previous + "," + previous + "]"),
                valid.replace("[" + previous + "," + day + "]", "[" + previous + "]"))) {
            assertThatThrownBy(() -> UsPriceBasisProof.chart(json(invalid), "AVGO", SESSIONS, CLOSE, CASH))
                    .isInstanceOf(UsPriceBasisProof.Rejected.class);
        }
    }

    private static ObjectNode chart() {
        long start = START.atStartOfDay(UsPriceBasisProof.NY).toEpochSecond();
        long end = END.atStartOfDay(UsPriceBasisProof.NY).toEpochSecond();
        return json("""
                {"chart":{"error":null,"result":[{"meta":{"symbol":"AVGO","currency":"USD","dataGranularity":"1d",
                  "exchangeTimezoneName":"America/New_York"},
                  "timestamp":[%d,%d],"events":{"dividends":{"%d":{"date":%d,"amount":1}}},
                  "indicators":{"quote":[{"open":[100,100],"high":[102,102],"low":[99,99],
                                   "close":[100,101],"volume":[9007199254740993,1200]}],
                                "adjclose":[{"adjclose":[99,101]}]}}]}}
                """.formatted(start, end, end, end));
    }

    private static ObjectNode json(String value) {
        return (ObjectNode) UsPriceBasisProof.parse(value.getBytes(StandardCharsets.UTF_8));
    }
}
