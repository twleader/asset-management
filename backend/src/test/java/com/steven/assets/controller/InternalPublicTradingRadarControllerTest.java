package com.steven.assets.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.steven.assets.dto.TradingRadarDto;
import com.steven.assets.service.TradingRadarService;
import com.steven.assets.service.PublicTradingRadarProjectionService;
import com.steven.assets.service.PublicTradingRadarProjectionService.PublicTradingRadarProjectionException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 以真實 Spring advice 排序驗證：查無／不合法 selector 必須是 404／400，不可被全域 handler 吞成 500。 */
class InternalPublicTradingRadarControllerTest {
    private static PublicTradingRadarProjectionException error(HttpStatus status) {
        try {
            var c = PublicTradingRadarProjectionException.class.getDeclaredConstructor(HttpStatus.class);
            c.setAccessible(true);
            return c.newInstance(status);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MockMvc mvc(PublicTradingRadarProjectionService service) {
        var ctx = new GenericWebApplicationContext(new MockServletContext());
        ctx.registerBean("projectionService", PublicTradingRadarProjectionService.class, () -> service);
        new AnnotatedBeanDefinitionReader(ctx).register(WebConfig.class);
        ctx.refresh();
        return MockMvcBuilders.webAppContextSetup(ctx).build();
    }

    @org.springframework.context.annotation.Configuration
    @EnableWebMvc
    static class WebConfig {
        // 全域 handler 先註冊（與正式環境相同），只有 @Order 能讓雷達 advice 優先。
        @org.springframework.context.annotation.Bean GlobalExceptionHandler globalAdvice() {
            return new GlobalExceptionHandler();
        }
        @org.springframework.context.annotation.Bean InternalPublicTradingRadarController controller(
                PublicTradingRadarProjectionService service) {
            return new InternalPublicTradingRadarController(service);
        }
        @org.springframework.context.annotation.Bean InternalPublicTradingRadarExceptionAdvice radarAdvice() {
            return new InternalPublicTradingRadarExceptionAdvice();
        }
    }

    @Test
    void missingStockIs404NotMaskedByGlobalHandler() throws Exception {
        var service = mock(PublicTradingRadarProjectionService.class);
        when(service.stock("ZZZZ", "美股")).thenThrow(error(HttpStatus.NOT_FOUND));
        mvc(service).perform(get("/internal/public-trading-radar/current/stock")
                        .param("stockCode", "ZZZZ").param("market", "美股"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Public trading radar request failed"));
    }

    @Test
    void invalidSelectorIs400() throws Exception {
        var service = mock(PublicTradingRadarProjectionService.class);
        when(service.stock("bad!", "台股")).thenThrow(error(HttpStatus.BAD_REQUEST));
        mvc(service).perform(get("/internal/public-trading-radar/current/stock")
                        .param("stockCode", "bad!").param("market", "台股"))
                .andExpect(status().isBadRequest());
    }

    private static final String DETAILS = "/internal/public-trading-radar/current/details";

    @Test
    void rejectUnknownMissingOrDuplicateParametersAndNonTaiwanMarketsBeforeAnyRead() throws Exception {
        var reader = mock(TradingRadarService.class);
        var mvc = mvc(new PublicTradingRadarProjectionService(reader));
        for (var request : List.of(
                get(DETAILS).param("market", "台股"),
                get(DETAILS).param("stockCodes", "0050"),
                get(DETAILS).param("market", "台股", "台股").param("stockCodes", "0050"),
                get(DETAILS).param("market", "台股").param("stockCodes", "0050", "2330"),
                get(DETAILS).param("market", "台股").param("stockCodes", "0050").param("email", "x@example.invalid"),
                get(DETAILS).param("market", "台股").param("stockCodes", "0050").param("ownerId", "1"),
                get(DETAILS).param("market", "台股 ").param("stockCodes", "0050"),
                get(DETAILS).param("market", "美股").param("stockCodes", "0050"))) {
            mvc.perform(request).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.title").value("Public trading radar request failed"));
        }
        verifyNoInteractions(reader);
    }

    @Test
    void returnsArrayOnlyWhenEveryExactTaiwanSelectorWasFound() throws Exception {
        var json = new ObjectMapper();
        var tw = json.convertValue(Map.of("stockCode", "0050", "market", "台股"), TradingRadarDto.StockDecision.class);
        var us = json.convertValue(Map.of("stockCode", "2330", "market", "美股"), TradingRadarDto.StockDecision.class);
        var reader = mock(TradingRadarService.class);
        when(reader.getCurrent()).thenReturn(new TradingRadarDto.Response("RULES", "GATE", "2026-12-18T01:07:00Z",
                null, null, List.of(tw, us), 0, List.of()));
        var mvc = mvc(new PublicTradingRadarProjectionService(reader));
        mvc.perform(get(DETAILS).param("market", "台股").param("stockCodes", "0050"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].stock.stockCode").value("0050"))
                .andExpect(jsonPath("$[0].stock.market").value("台股"));
        mvc.perform(get(DETAILS).param("market", "台股").param("stockCodes", "0050,2330"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Public trading radar request failed"))
                .andExpect(jsonPath("$.detail").value("公開交易雷達選擇條件不合法或不存在"))
                .andExpect(jsonPath("$.stock").doesNotExist());
        verify(reader, times(2)).getCurrent();
        verifyNoMoreInteractions(reader);
    }
}
