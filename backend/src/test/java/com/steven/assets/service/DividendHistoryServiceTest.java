package com.steven.assets.service;

import com.steven.assets.model.CanonicalDividend.*;
import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.StockPriceHistoryRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DividendHistoryServiceTest {
    @Test void bothGetPathsOnlyReadCanonicalPortAndPreservePrecisionQualityAndSafeEnrichment(){
        var port=mock(CanonicalDividendDisplayReadPort.class);var key=new Key("2330","台股");
        var day=new Day(LocalDate.of(2026,3,17),new BigDecimal("6.00003573"),BigDecimal.ZERO,LocalDate.of(2026,4,9),null,
                "FinMind[TaiwanStockDividend]",1L,1L,Instant.parse("2026-11-04T09:00:00Z"),"RESOLVED",null,"key",true,false,
                new BigDecimal(".60000357"),new BigDecimal("1000"),0);
        when(port.read(eq(List.of(key)),any())).thenReturn(Map.of(key,new Display("2330","台股",List.of(day))));
        var service=new DividendHistoryService(port);
        for(var result:List.of(service.findFromDb("2330","台股",10),service.findFromDbReadOnly("2330","台股",10))){
            assertThat(result.quality()).isEqualTo("RESOLVED");assertThat(result.rows().getFirst().cashDividend()).isEqualByComparingTo("6.00003573");
            assertThat(result.rows().getFirst().previousClose()).isEqualByComparingTo("1000");assertThat(result.rows().getFirst().fillDays()).isZero();
            assertThat(result.annualSummaries().getFirst().cashDividend()).isEqualByComparingTo("6.00003573");
            assertThat(result.annualSummaries().getFirst().yieldPct()).isEqualByComparingTo(".600004");
        }
        verify(port,times(2)).read(eq(List.of(key)),any());verifyNoMoreInteractions(port);
    }
    @Test void unknownAndUndatedKeepYearTotalsUnknownAndSourcesAreNotFirstRow(){
        var port=mock(CanonicalDividendDisplayReadPort.class);var key=new Key("X","台股");
        var one=new Day(LocalDate.of(2026,1,1),BigDecimal.ONE,BigDecimal.ZERO,null,null,"sourceA",1L,1L,Instant.now(),"RESOLVED",null,"a",true,false);
        var two=new Day(LocalDate.of(2026,2,1),null,null,null,null,"sourceB",null,null,null,"UNRESOLVED","來源無法核對","b",false,false);
        when(port.read(eq(List.of(key)),any())).thenReturn(Map.of(key,new Display("X","台股",List.of(one,two),List.of(new Undated(2026,"sourceC","缺日期")))));
        var result=new DividendHistoryService(port).findFromDb("X","台股",10);
        assertThat(result.quality()).isEqualTo("UNRESOLVED");assertThat(result.rows()).hasSize(3);assertThat(result.annualSummaries().getFirst().cashDividend()).isNull();
        assertThat(result.annualSummaries().getFirst().unavailableCount()).isEqualTo(2);assertThat(result.source()).contains("sourceA","sourceB");
    }
    @Test void emptyIsUnknownAndReadFailuresDoNotBecomeZero(){
        var port=mock(CanonicalDividendDisplayReadPort.class);when(port.read(any(),any())).thenReturn(Map.of());
        var service=new DividendHistoryService(port);assertThat(service.findFromDb("X","台股",10).quality()).isEqualTo("UNRESOLVED");
        when(port.read(any(),any())).thenThrow(new IllegalStateException("unavailable"));
        assertThatThrownBy(()->service.findFromDb("X","台股",10)).isInstanceOf(IllegalStateException.class);
    }    @Test void usRowsAndAnnualYieldNeverExposeUnknownSplitPriceBasis() {
        var port=mock(CanonicalDividendDisplayReadPort.class);var key=new Key("AAPL","美股");
        var day=new Day(LocalDate.of(2026,3,17),new BigDecimal(".82"),BigDecimal.ZERO,null,null,"NASDAQ.stocks",1L,1L,Instant.now(),"RESOLVED",null,"key",true,false,new BigDecimal("1.6"),new BigDecimal("50"),0);
        when(port.read(eq(List.of(key)),any())).thenReturn(Map.of(key,new Display("AAPL","美股",List.of(day))));
        var result=new DividendHistoryService(port).findFromDb("AAPL","美股",10);
        assertThat(result.rows().getFirst().cashDividend()).isEqualByComparingTo(".82");assertThat(result.rows().getFirst().yieldPct()).isNull();
        assertThat(result.rows().getFirst().previousClose()).isNull();assertThat(result.rows().getFirst().fillDays()).isNull();assertThat(result.annualSummaries().getFirst().yieldPct()).isNull();
        assertThat(result.annualSummaries().getFirst().cashDividend()).isEqualByComparingTo(".82");
    }

    static final Key TW=new Key("0056","台股");
    static final LocalDate EX=LocalDate.of(2027,1,22);
    StockPriceHistoryRepository prices=mock(StockPriceHistoryRepository.class);
    static Day future(LocalDate date,String cash,String previous){return new Day(date,new BigDecimal(cash),BigDecimal.ZERO,null,null,"FUBON_SDK",1L,1L,null,"FUTURE_PARTIAL",null,"k"+date,false,false,null,previous==null?null:new BigDecimal(previous),null);}
    static StockPriceHistory price(String date,String close){return StockPriceHistory.builder().tradingDate(LocalDate.parse(date)).closePrice(new BigDecimal(close)).build();}
    com.steven.assets.model.marketdata.MarketDataResults.DividendHistoryResult estimate(String now,Key key,List<Day> days,StockPriceHistory... rows){
        var port=mock(CanonicalDividendDisplayReadPort.class);
        when(port.read(any(),any())).thenReturn(Map.of(key,new Display(key.code(),key.market(),days)));
        // 依查詢區間過濾，讓區間邊界成為斷言的一部分。
        doAnswer(inv->{
            LocalDate from=inv.getArgument(2),to=inv.getArgument(3);
            return Arrays.stream(rows).filter(r->!r.getTradingDate().isBefore(from)&&!r.getTradingDate().isAfter(to)).toList();})
                .when(prices).findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),any(),any(),any());
        return new DividendHistoryService(port,prices,Clock.fixed(Instant.parse(now),ZoneOffset.UTC)).findFromDb(key.code(),key.market(),10);
    }
    @Test void estimateUsesYesterdayBeforeCloseAndTodayFromHalfPastOne(){
        var rows=new StockPriceHistory[]{price("2027-01-06","40"),price("2027-01-07","43")};
        var before=estimate("2027-01-07T05:29:59Z",TW,List.of(future(EX,"1.72",null)),rows).rows().getFirst();
        assertThat(before.estimatedPreviousClose()).isEqualByComparingTo("40");assertThat(before.estimatedYieldPct()).isEqualTo(new BigDecimal("4.3000"));
        assertThat(before.estimatedPriceDate()).isEqualTo("2027-01-06");assertThat(before.previousClose()).isNull();assertThat(before.yieldPct()).isNull();
        var result=estimate("2027-01-07T05:30:00Z",TW,List.of(future(EX,"1.72",null)),rows);
        assertThat(result.rows().getFirst().estimatedPriceDate()).isEqualTo("2027-01-07");assertThat(result.rows().getFirst().estimatedYieldPct()).isEqualTo(new BigDecimal("4.0000"));
        assertThat(result.annualSummaries().getFirst().estimatedYieldPct()).isEqualTo(new BigDecimal("4.000000"));assertThat(result.annualSummaries().getFirst().yieldPct()).isNull();
    }
    @Test void exDateTodayNeverUsesItsOwnClose(){
        var row=estimate("2027-01-22T06:00:00Z",TW,List.of(future(EX,"1.72",null)),price("2027-01-21","40"),price("2027-01-22","38")).rows().getFirst();
        assertThat(row.estimatedPriceDate()).isEqualTo("2027-01-21");
    }
    @Test void priceFourteenDaysOldIsTooStaleWhileThirteenIsAccepted(){
        var days=List.of(future(EX,"1.72",null));
        assertThat(estimate("2027-01-20T06:00:00Z",TW,days,price("2027-01-06","40")).rows().getFirst().estimatedPreviousClose()).isNull();
        assertThat(estimate("2027-01-20T06:00:00Z",TW,days,price("2027-01-07","40")).rows().getFirst().estimatedPriceDate()).isEqualTo("2027-01-07");
    }
    @Test void actualPastUsAndZeroCashRowsNeverReadPrices(){
        String now="2027-01-07T06:00:00Z";
        var actual=estimate(now,TW,List.of(future(EX,"1.72","41"),future(LocalDate.of(2027,1,6),"1",null),future(LocalDate.of(2027,2,6),"0",null)),price("2027-01-06","40"));
        assertThat(actual.rows()).allSatisfy(r->assertThat(r.estimatedPreviousClose()).isNull());assertThat(actual.annualSummaries().getFirst().estimatedYieldPct()).isNull();
        assertThat(estimate(now,new Key("AAPL","美股"),List.of(future(EX,"1.72",null)),price("2027-01-06","40")).rows().getFirst().estimatedYieldPct()).isNull();
        verify(prices,never()).findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),any(),any(),any());
    }
    @Test void annualEstimateYieldsToActualAndMultipleFutureRowsReadPricesOnce(){
        String now="2027-01-07T06:00:00Z";var later=LocalDate.of(2027,4,22);
        var two=estimate(now,TW,List.of(future(EX,"1",null),future(later,"2",null)),price("2027-01-06","40"));
        assertThat(two.rows()).allSatisfy(r->assertThat(r.estimatedPreviousClose()).isEqualByComparingTo("40"));
        assertThat(two.annualSummaries().getFirst().estimatedYieldPct()).isEqualTo(new BigDecimal("7.500000"));
        verify(prices,times(1)).findByStockCodeAndMarketAndTradingDateBetweenOrderByTradingDateAsc(any(),any(),any(),any());
        var mixed=estimate(now,TW,List.of(future(LocalDate.of(2027,1,5),"1","50"),future(EX,"1",null)),price("2027-01-06","40"));
        assertThat(mixed.annualSummaries().getFirst().yieldPct()).isEqualTo(new BigDecimal("4.000000"));
        assertThat(mixed.annualSummaries().getFirst().estimatedYieldPct()).isNull();
    }
}
