package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.client.BotFxFetchClient;
import com.steven.assets.externalmaterials.client.ExchangeRateFetchClient;
import com.steven.assets.externalmaterials.client.MegaFxFetchClient;
import com.steven.assets.externalmaterials.client.YahooFxFetchClient;
import com.steven.assets.externalmaterials.model.marketdata.FxRateQuote;
import com.steven.assets.externalmaterials.model.marketdata.FxSpotQuote;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExchangeRatePairHistoryTest {
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final Instant NOW = Instant.parse("2026-12-18T08:00:00Z");
    private static final LocalDate DAY = NOW.atZone(TAIPEI).toLocalDate();
    private static final BigDecimal BUY = new BigDecimal("0.02288");
    private static final BigDecimal SELL = new BigDecimal("0.02678");
    private final StockSourceQuery store = mock(StockSourceQuery.class);
    private final BotFxFetchClient bot = mock(BotFxFetchClient.class);
    private final MegaFxFetchClient mega = mock(MegaFxFetchClient.class);
    private final YahooFxFetchClient yahoo = mock(YahooFxFetchClient.class);
    private final HistoricalBackfillService history = mock(HistoricalBackfillService.class);
    private final ExchangeRatePoller poller = new ExchangeRatePoller(bot, mega, yahoo, history, store,
            null, null, Clock.fixed(NOW, TAIPEI));

    @Test
    void fixedCurrenciesAugmentFundsWithoutTaiwanDollarOrDuplicates() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString(1)).thenReturn("TWD", "JPY", "ZAR");
            for (int i = 0; i < 3; i++) handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class));
        assertThat(new StockSourceQuery(jdbc).collectTrackedCurrencies())
                .containsExactlyInAnyOrder("USD", "JPY", "CNY", "KRW", "ZAR");
    }

    @Test
    void startupCorrectsFullHistoryEvenWhenAlreadyCompleteAndIsolatesFailures() {
        var source = mock(ExchangeRateFetchClient.class);
        var service = new HistoricalBackfillService(null, source, null, store, null);
        LocalDate today = LocalDate.now(TAIPEI);
        LocalDate since = today.minusYears(10);
        when(store.findMinRateDate(anyString())).thenReturn(Optional.of(since.minusYears(1)));
        when(source.fetchQuotedRange("JPY", since)).thenThrow(new IllegalStateException("outage"));
        when(source.fetchQuotedRange("CNY", since)).thenReturn(List.of());
        var krw = new FxRateQuote(today.minusDays(1), BUY, SELL, "CASH");
        when(source.fetchQuotedRange("KRW", since)).thenReturn(List.of(krw,
                new FxRateQuote(since.minusDays(1), BUY, SELL, "CASH")));
        service.startupExchangeRates();
        for (String currency : List.of("CNY", "KRW", "JPY")) {
            verify(source, timeout(3000)).fetchQuotedRange(currency, since);
        }
        verify(store, timeout(3000)).upsertQuotedRates("KRW", List.of(krw));
        verifyNoMoreInteractions(store);
    }

    @Test
    void closeRechecksRecentDaysEvenAfterIntradayWritesWithoutChangingLegacyWindows() {
        when(store.collectTrackedCurrencies()).thenReturn(Set.of("JPY", "CNY", "KRW", "USD", "ZAR"));
        poller.dailyExchangeRateUpdate();
        for (String c : List.of("JPY", "CNY", "KRW")) {
            verify(history).backfillExchangeRateFrom(c, DAY.minusDays(5));
        }
        verify(history).backfillExchangeRateFrom("USD", DAY.minusYears(2).minusMonths(1));
        verify(history).backfillExchangeRate("ZAR", DAY.minusDays(5));
        verifyNoMoreInteractions(history);
    }

    @Test
    void noIntradayOrManualSpotForKrw() {
        assertThat(poller.updateOne("KRW", DAY)).isFalse();
        assertThat(poller.refreshBotNow("KRW")).isFalse();
        verifyNoInteractions(store, bot, mega, yahoo);
    }

    @Test
    void intradayValidSpotIsMarkedAndInvalidOrStaleQuotesAreIgnored() {
        when(bot.fetchSpot("JPY")).thenReturn(Optional.of(new FxSpotQuote(BigDecimal.ZERO, SELL)));
        when(mega.fetchSpot("JPY")).thenReturn(Optional.of(new FxSpotQuote(BUY, SELL, NOW)));
        assertThat(poller.updateOne("JPY", DAY)).isTrue();
        verify(store).upsertQuotedRates("JPY", List.of(new FxRateQuote(DAY, BUY, SELL, "SPOT")));
        when(bot.fetchSpot("CNY")).thenReturn(Optional.of(new FxSpotQuote(SELL, BUY)));
        when(mega.fetchSpot("CNY")).thenReturn(Optional.of(new FxSpotQuote(BUY, SELL, NOW.minusSeconds(86400))));
        assertThat(poller.updateOne("CNY", DAY)).isFalse();
        verifyNoMoreInteractions(store);
        verifyNoInteractions(yahoo);
    }

    @Test
    void batchWritesBothPricesAndSourceBasisTogetherAndRejectsMixedBasis() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var repository = new StockSourceQuery(jdbc);
        var cash = new FxRateQuote(DAY, BUY, SELL, "CASH");
        assertThatIllegalArgumentException().isThrownBy(() -> repository.upsertQuotedRates("CNY", List.of(cash)));
        assertThatIllegalArgumentException().isThrownBy(() -> repository.upsertQuotedRates("KRW",
                List.of(new FxRateQuote(DAY, BUY, SELL, null))));
        verifyNoInteractions(jdbc);
        PreparedStatement ps = mock(PreparedStatement.class);
        doAnswer(call -> {
            ParameterizedPreparedStatementSetter<FxRateQuote> setter = call.getArgument(3);
            setter.setValues(ps, cash);
            return new int[][]{{1}};
        }).when(jdbc).batchUpdate(contains("quote_basis=EXCLUDED.quote_basis"), eq(List.of(cash)), anyInt(), any());
        repository.upsertQuotedRates("KRW", List.of(cash));
        verify(ps).setString(1, "KRW");
        verify(ps).setObject(2, DAY);
        verify(ps).setBigDecimal(3, BUY);
        verify(ps).setBigDecimal(4, SELL);
        verify(ps).setString(5, "CASH");
        repository.upsertExchangeRate("ZAR", DAY, BUY, SELL);
        verify(jdbc).update(contains("quote_basis=EXCLUDED.quote_basis"), eq("ZAR"), eq(DAY), eq(BUY), eq(SELL), isNull());
    }
}
