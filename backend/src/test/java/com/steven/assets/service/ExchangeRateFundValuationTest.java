package com.steven.assets.service;

import com.steven.assets.model.ExchangeRateHistory;
import com.steven.assets.model.FundDividendHistory;
import com.steven.assets.model.FundMaster;
import com.steven.assets.model.FundNav;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.repository.FundDividendHistoryRepository;
import com.steven.assets.repository.FundMasterRepository;
import com.steven.assets.repository.FundNavRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ExchangeRateFundValuationTest {
    @ParameterizedTest
    @CsvSource({
            "KRW,CASH,0.02288,false", "KRW,SPOT,0.02288,false", "CNY,CASH,4.80,false", "CNY,,4.80,false",
            "JPY,,0.20,false", "JPY,SPOT,,false", "JPY,SPOT,0,false", "CNY,SPOT,-1,false",
            "CNY,SPOT,4.90,true", "JPY,SPOT,0.2055,true", "USD,,33.05,true", "ZAR,,1.9,true"
    })
    void bothFundConsumersRequireAnEligibleBuyingRate(String currency, String basis, BigDecimal buy, boolean eligible) {
        var funds = mock(FundMasterRepository.class);
        var navs = mock(FundNavRepository.class);
        var dividends = mock(FundDividendHistoryRepository.class);
        var history = mock(ExchangeRateHistoryRepository.class);
        var date = LocalDate.of(2026, 12, 18);
        var master = FundMaster.builder().fundCode("A").currency(currency).build();
        var nav = FundNav.builder().nav(BigDecimal.TEN).navDate(date).build();
        var dividend = FundDividendHistory.builder().amount(BigDecimal.TWO).build();
        var fx = ExchangeRateHistory.builder().currency(currency).rateDate(date).quoteBasis(basis)
                .buyRate(buy).sellRate(new BigDecimal("35.00")).build();
        when(funds.findById("A")).thenReturn(Optional.of(master));
        when(navs.findFirstByFundCodeAndNavDateLessThanEqualOrderByNavDateDesc("A", date)).thenReturn(Optional.of(nav));
        when(dividends.findByFundCodeAndBaseDateBetweenOrderByBaseDateDesc("A", date.minusYears(1), date))
                .thenReturn(List.of(dividend));
        when(history.findClosestRate(currency, date)).thenReturn(Optional.of(fx));
        var navValue = new FundNavService(funds, navs, history).getNavTwdOnDate("A", date);
        var dividendValue = new FundDividendService(funds, dividends, history).getAnnualEstimateOnDate("A", date);
        if (eligible) {
            assertThat(navValue.orElseThrow().twdPerUnit()).isEqualByComparingTo(buy.multiply(BigDecimal.TEN));
            assertThat(dividendValue.orElseThrow().annualPerUnitTwd()).isEqualByComparingTo(buy.multiply(BigDecimal.TWO));
        } else {
            assertThat(navValue).isEmpty();
            assertThat(dividendValue).isEmpty();
        }
    }
}
