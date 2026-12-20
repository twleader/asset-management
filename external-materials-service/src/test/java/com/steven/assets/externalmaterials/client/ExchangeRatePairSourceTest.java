package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.model.marketdata.FxRateQuote;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExchangeRatePairSourceTest {
    private static final Instant CAPTURED = Instant.parse("2026-12-18T08:20:00Z");

    private static List<FxRateQuote> parse(String currency, String row) throws IOException {
        String raw = """
                {"status":200,"data":[{"date":"2026-12-18","currency":"%s",%s}]}
                """.formatted(currency, row);
        return ExchangeRateFetchClient.parseQuotedRates(currency, raw, CAPTURED);
    }

    @Test
    void krwRetainsBothFifthDecimalsAndUsesOnlyCash() throws Exception {
        var row = parse("KRW", """
                "spot_buy":0,"spot_sell":0,"cash_buy":0.02288,"cash_sell":0.02678
                """).getFirst();
        assertThat(row.buyRate()).isEqualByComparingTo("0.02288");
        assertThat(row.sellRate()).isEqualByComparingTo("0.02678");
        assertThat(row.quoteBasis()).isEqualTo("CASH");
        assertThat(row.rateDate()).isEqualTo(LocalDate.parse("2026-12-18"));
        assertThat(parse("KRW", "\"cash_buy\":0.02288,\"spot_sell\":0.02678")).isEmpty();
    }

    @Test
    void yenAndYuanUseOnlyTheSpotPairAndRejectMalformedQuotes() throws Exception {
        for (String currency : List.of("JPY", "CNY")) {
            String cash = "\"cash_buy\":0.1962,\"cash_sell\":0.2090,";
            var row = parse(currency, cash + "\"spot_buy\":0.2035,\"spot_sell\":0.2075").getFirst();
            assertThat(row.buyRate()).isEqualByComparingTo("0.2035");
            assertThat(row.sellRate()).isEqualByComparingTo("0.2075");
            assertThat(row.quoteBasis()).isEqualTo("SPOT");
            for (String invalid : List.of("-1", "null", "0", "0.2075", "0.21", "\"-\"")) {
                assertThat(parse(currency, cash + "\"spot_buy\":" + invalid + ",\"spot_sell\":0.2075")).isEmpty();
            }
            assertThat(parse(currency, cash + "\"spot_buy\":0.2035")).isEmpty();
        }
    }

    @Test
    void ignoresRowsWithFutureDateOrWrongCurrency() throws Exception {
        String raw = """
                {"status":200,"data":[
                    {"date":"2026-12-19","currency":"CNY","spot_buy":4.9,"spot_sell":5},
                    {"date":"2026-12-18","currency":"JPY","spot_buy":0.20,"spot_sell":0.21}]}
                """;
        assertThat(ExchangeRateFetchClient.parseQuotedRates("CNY", raw, CAPTURED)).isEmpty();
    }

    @Test
    void bankCsvNeverConvertsNegativePlaceholdersToRates() {
        assertThat(BotFxFetchClient.parse("-1")).isNull();
        assertThat(BotFxFetchClient.parse("0")).isNull();
        assertThat(BotFxFetchClient.parse("\"0.2035\"")).isEqualByComparingTo("0.2035");
    }
}
