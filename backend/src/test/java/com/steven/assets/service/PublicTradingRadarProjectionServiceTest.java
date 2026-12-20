package com.steven.assets.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.dto.TradingRadarDto;
import com.steven.assets.service.PublicTradingRadarProjectionService.PublicTradingRadarProjectionException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Requirements 111: no refresh/snapshot path; every valid public projection performs exactly one current read. */
class PublicTradingRadarProjectionServiceTest {

    @Test
    void listProjectsACompactCurrentResultWithExactlyOneRead() {
        TradingRadarService currentReader = mock(TradingRadarService.class);
        TradingRadarDto.Response current = emptyCurrent();
        when(currentReader.getCurrent()).thenReturn(current);

        var result = new PublicTradingRadarProjectionService(currentReader).list();

        assertThat(result.ruleVersion()).isEqualTo("RULES");
        assertThat(result.actionPolicyVersion()).isEqualTo("GATE");
        assertThat(result.generatedAt()).isEqualTo("2026-08-26T00:00:00Z");
        assertThat(result.stocks()).isEmpty();
        assertThat(result.publicInformation()).isEmpty();
        verify(currentReader).getCurrent();
    }

    @Test
    void malformedSelectorDoesNotReadCurrentAndMissingExactPairIsA404AfterOneRead() {
        TradingRadarService invalidReader = mock(TradingRadarService.class);
        PublicTradingRadarProjectionService invalidService = new PublicTradingRadarProjectionService(invalidReader);

        assertThatThrownBy(() -> invalidService.stock("bad!", "台股"))
                .isInstanceOf(PublicTradingRadarProjectionService.PublicTradingRadarProjectionException.class)
                .satisfies(error -> assertThat(
                        ((PublicTradingRadarProjectionService.PublicTradingRadarProjectionException) error).status())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(invalidReader);

        TradingRadarService missingReader = mock(TradingRadarService.class);
        when(missingReader.getCurrent()).thenReturn(emptyCurrent());
        PublicTradingRadarProjectionService missingService = new PublicTradingRadarProjectionService(missingReader);

        assertThatThrownBy(() -> missingService.stock("2330", "台股"))
                .isInstanceOf(PublicTradingRadarProjectionService.PublicTradingRadarProjectionException.class)
                .satisfies(error -> assertThat(
                        ((PublicTradingRadarProjectionService.PublicTradingRadarProjectionException) error).status())
                        .isEqualTo(HttpStatus.NOT_FOUND));
        verify(missingReader).getCurrent();
    }

    @Test void listAndDetailProjectTheSameImmutableIntradayReceiptWithoutRecalculation() throws Exception {
        var stock = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"stockCode":"2330","market":"台股","intradayCandleConfirmation":{
                 "status":"WAIT","reason":"ONE_MINUTE_WEAKENING","sourceDate":"2026-10-08",
                 "observedAt":"2026-10-08T01:13:59Z","lastCompletedAt":"2026-10-08T01:12:00Z",
                 "fiveMinuteAt":"2026-10-08T01:10:00Z","oneMinuteAt":"2026-10-08T01:12:00Z",
                 "aggregationSource":"LOCAL_AGGREGATED_FUBON_1M"}}
                """, TradingRadarDto.StockDecision.class);
        TradingRadarService reader = mock(TradingRadarService.class);
        when(reader.getCurrent()).thenReturn(new TradingRadarDto.Response("RULES", "GATE",
                "2026-10-08T01:14:00Z", null, null, List.of(stock), 0, List.of()));
        var projection = new PublicTradingRadarProjectionService(reader);
        assertThat(projection.list().stocks().getFirst().intradayCandleConfirmation())
                .isSameAs(stock.intradayCandleConfirmation());
        assertThat(projection.stock("2330", "台股").stock().intradayCandleConfirmation())
                .isSameAs(stock.intradayCandleConfirmation());
        org.mockito.Mockito.verify(reader, org.mockito.Mockito.times(2)).getCurrent();
        org.mockito.Mockito.verifyNoMoreInteractions(reader);
    }

    @Test
    void oneBatchMatchesCompleteSingleResponsesFromTheSameSnapshotInRequestOrder() throws Exception {
        var json = new ObjectMapper();
        var current = json.readValue("""
                {"ruleVersion":"RULES","actionPolicyVersion":"GATE","generatedAt":"2026-12-18T01:07:00Z",
                 "market":{"regime":"TW","intraday":true,"liveUpdatedAt":"2026-12-18T01:06:47Z"},
                 "usMarket":{"regime":"US","intraday":false,"stale":true},
                 "stocks":[{"market":"美股","stockCode":"0050","score":7},
                           {"market":"台股","stockCode":"A-1.b","score":9},
                           {"market":"台股","stockCode":"0050","score":10,"price":123.45,
                            "priceUpdatedAt":"2026-12-18T01:06:48Z","week52Position":0.93,
                            "action":"WAIT","candidateAction":"HOLD","risks":["資料缺口"],
                            "evidence":{"actionGateReasons":["WAIT"],"nextDistributionMissingReason":"GAP"}},
                           {"market":"台股","stockCode":"0050","score":20}]}
                """, TradingRadarDto.Response.class);
        var reader = mock(TradingRadarService.class);
        when(reader.getCurrent()).thenReturn(current);
        var service = new PublicTradingRadarProjectionService(reader);
        var batch = service.details(query("0050,A-1.b"));

        verify(reader).getCurrent();
        verifyNoMoreInteractions(reader);
        assertThat(batch).hasSize(2);
        assertThat(batch.getFirst().stock()).isSameAs(current.stocks().get(2));
        assertThat(batch.getLast().stock()).isSameAs(current.stocks().get(1));
        assertThat(batch.getFirst().market()).isSameAs(current.market());
        assertThat(batch.getFirst().usMarket()).isSameAs(current.usMarket());
        assertThat(batch.getFirst().generatedAt()).isEqualTo(current.generatedAt());
        assertThat(batch.getFirst().ruleVersion()).isEqualTo(current.ruleVersion());
        assertThat(batch.getFirst().actionPolicyVersion()).isEqualTo(current.actionPolicyVersion());
        var singles = List.of(service.stock("0050", "台股"), service.stock("A-1.b", "台股"));
        assertThat(json.writeValueAsBytes(batch)).isEqualTo(json.writeValueAsBytes(singles));
        verify(reader, times(3)).getCurrent();
        verifyNoMoreInteractions(reader);
    }

    @Test
    void eachBatchReadsANewSnapshotAndBoundsAreInclusive() {
        List<String> codes = IntStream.range(0, 40).mapToObj(i -> "%012d".formatted(i)).toList();
        ObjectMapper json = new ObjectMapper();
        var stocks = codes.stream().map(code -> json.convertValue(Map.of("stockCode", code, "market", "台股"),
                TradingRadarDto.StockDecision.class)).toList();
        var reader = mock(TradingRadarService.class);
        when(reader.getCurrent()).thenReturn(
                new TradingRadarDto.Response("RULES", "GATE", "2026-12-18T01:07:00Z", null, null, stocks, 0, List.of()),
                new TradingRadarDto.Response("RULES", "GATE", "2026-12-18T04:01:00Z", null, null, stocks, 0, List.of()));
        var service = new PublicTradingRadarProjectionService(reader);
        assertThat(service.details(query(codes.getFirst()))).singleElement()
                .satisfies(detail -> assertThat(detail.generatedAt()).isEqualTo("2026-12-18T01:07:00Z"));
        var full = service.details(query(String.join(",", codes)));
        assertThat(full).extracting(detail -> detail.stock().stockCode()).containsExactlyElementsOf(codes);
        assertThat(full).allSatisfy(detail -> assertThat(detail.generatedAt()).isEqualTo("2026-12-18T04:01:00Z"));
        verify(reader, times(2)).getCurrent();
        verifyNoMoreInteractions(reader);
    }

    @Test
    void rejectMalformedCsvBeforeAssemblingAnyMarketData() {
        var reader = mock(TradingRadarService.class);
        var service = new PublicTradingRadarProjectionService(reader);
        String tooMany = String.join(",", IntStream.range(0, 41).mapToObj(Integer::toString).toList());
        for (String codes : List.of("", ",", "0050,", ",0050", "0050,,2330", "0050,0050",
                " 0050", "0050 ", "0050, 2330", "0050\n", "００５０", "1234567890123", "a/b", "a%2Cb", tooMany)) {
            assertThatThrownBy(() -> service.details(query(codes))).as("stockCodes=%s", codes)
                    .isInstanceOfSatisfying(PublicTradingRadarProjectionException.class,
                            ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verifyNoInteractions(reader);
    }

    private static Map<String, List<String>> query(String codes) {
        return Map.of("stockCodes", List.of(codes), "market", List.of("台股"));
    }

    private static TradingRadarDto.Response emptyCurrent() {
        return new TradingRadarDto.Response("RULES", "GATE", "2026-08-26T00:00:00Z",
                null, null, List.of(), 0, List.of());
    }
}
