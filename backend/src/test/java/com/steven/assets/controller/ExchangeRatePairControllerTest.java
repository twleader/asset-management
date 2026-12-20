package com.steven.assets.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.model.ExchangeRateHistory;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.service.ExchangeRatePairService;
import com.steven.assets.service.export.ExcelDocRenderer;
import com.steven.assets.service.port.HistoricalDataPort;
import com.steven.assets.util.MarketZones;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ExchangeRatePairControllerTest {
    private static final String PAIR = "/api/market-data/exchange-rate/pair";
    private final ExchangeRateHistoryRepository repository = mock(ExchangeRateHistoryRepository.class);
    private final HistoricalDataPort external = mock(HistoricalDataPort.class);
    private final ExchangeRatePairService service = new ExchangeRatePairService(repository, external, new ExcelDocRenderer());
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ExchangeRatePairController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                    new MappingJackson2HttpMessageConverter(new ObjectMapper().findAndRegisterModules())).build();

    @Test
    void requiresDistinctSupportedCodesAndValidRangeBeforeAnyIo() throws Exception {
        for (String query : List.of("", "?quote=TWD", "?base=USD", "?base=USD&quote=USD", "?base=usd&quote=JPY",
                "?base=USD&quote=EUR", "?base=JPY&quote=USD&months=4", "?base=JPY&quote=USD&months=invalid",
                "/export?base=USD&quote=TWD&start=2026-12-01",
                "/export?base=JPY&quote=CNY&start=2026-12-08&end=2026-12-07",
                "/export?base=JPY&quote=CNY&start=2026-02-29&end=2026-12-07")) {
            mvc.perform(get(PAIR + query)).andExpect(status().isBadRequest());
        }
        mvc.perform(post(PAIR + "/backfill?base=TWD&quote=TWD")).andExpect(status().isBadRequest());
        verifyNoInteractions(repository, external);
    }

    @Test
    void queryReturnsDatedValuesAndStatsAndDownloadKeepsDirection() throws Exception {
        LocalDate today = LocalDate.now(MarketZones.TW_ZONE);
        var krw = ExchangeRateHistory.builder().currency("KRW").quoteBasis("CASH").rateDate(today)
                .buyRate(new BigDecimal("0.02288")).sellRate(new BigDecimal("0.02678")).build();
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(
                List.of("KRW"), today.minusYears(10), today)).thenReturn(List.of(krw));
        mvc.perform(get(PAIR + "?base=KRW&quote=TWD"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.base").value("KRW"))
                .andExpect(jsonPath("$.quote").value("TWD")).andExpect(jsonPath("$.derived").value(false))
                .andExpect(jsonPath("$.basis").value("CASH")).andExpect(jsonPath("$.rates[0].buyRate").value(0.02288))
                .andExpect(jsonPath("$.rates[0].midRate").value(0.02483))
                .andExpect(jsonPath("$.rates[0].rateDate").value(today.toString()))
                .andExpect(jsonPath("$.stats.maxDate").value(today.toString()))
                .andExpect(jsonPath("$.stats.minDate").value(today.toString()))
                .andExpect(jsonPath("$.stats.range").value(0));
        var file = mvc.perform(get(PAIR + "/export?base=TWD&quote=KRW&start=2026-12-01&end=2026-12-07"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("TWD_KRW_20261201_20261207.xlsx")))
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(file).startsWith((byte) 'P', (byte) 'K');
        verifyNoInteractions(external);
    }

    @Test
    void emptyReadDiffersFromFailureAndPostReturnsActualCount() throws Exception {
        when(repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(anyCollection(), any(), any()))
                .thenReturn(List.of()).thenThrow(new IllegalStateException("DB unavailable"));
        mvc.perform(get(PAIR + "?base=JPY&quote=CNY&months=3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rates").isEmpty())
                .andExpect(jsonPath("$.stats").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get(PAIR + "?base=JPY&quote=CNY&months=3")).andExpect(status().isInternalServerError());
        when(external.backfillExchangeRateFrom(eq("CNY"), any())).thenReturn(Map.of("currency", "CNY", "records", 2424));
        mvc.perform(post(PAIR + "/backfill?base=TWD&quote=CNY"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.counts.CNY").value(2424));
    }
}
