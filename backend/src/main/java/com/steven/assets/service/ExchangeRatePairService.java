package com.steven.assets.service;

import com.steven.assets.dto.ExchangeRatePairDto;
import com.steven.assets.dto.ExchangeRatePairDto.Rate;
import com.steven.assets.dto.ExchangeRatePairDto.Stats;
import com.steven.assets.dto.HistoryExport;
import com.steven.assets.model.ExchangeRateHistory;
import com.steven.assets.repository.ExchangeRateHistoryRepository;
import com.steven.assets.service.export.ExcelDocRenderer;
import com.steven.assets.service.export.ExportDoc;
import com.steven.assets.service.export.ExportDoc.Format;
import com.steven.assets.service.port.HistoricalDataPort;
import com.steven.assets.util.MarketZones;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static java.math.RoundingMode.HALF_UP;

/** 以同一資料日的台幣牌價換算，查詢和手動下載均不觸發資料更新。 */
@Service
public class ExchangeRatePairService {
    private static final Set<String> CURRENCIES = Set.of("TWD", "USD", "JPY", "KRW", "CNY");
    private static final Set<Integer> MONTHS = Set.of(1, 3, 6, 12, 24, 36, 60, 120);
    private static final int SCALE = 10;
    private static final Prices TWD = new Prices(BigDecimal.ONE, BigDecimal.ONE);

    private final ExchangeRateHistoryRepository repository;
    private final HistoricalDataPort external;
    private final ExcelDocRenderer excel;
    private final Clock clock;

    @Autowired
    public ExchangeRatePairService(ExchangeRateHistoryRepository repository, HistoricalDataPort external,
                                   ExcelDocRenderer excel) {
        this(repository, external, excel, Clock.systemUTC());
    }

    ExchangeRatePairService(ExchangeRateHistoryRepository repository, HistoricalDataPort external,
                            ExcelDocRenderer excel, Clock clock) {
        this.repository = repository;
        this.external = external;
        this.excel = excel;
        this.clock = clock.withZone(MarketZones.TW_ZONE);
    }

    @Transactional(readOnly = true)
    public ExchangeRatePairDto history(String base, String quote, int months) {
        if (!MONTHS.contains(months)) throw new IllegalArgumentException("不支援的查詢期間");
        LocalDate today = LocalDate.now(clock);
        return query(base, quote, today.minusMonths(months), today);
    }

    public HistoryExport export(String base, String quote, LocalDate start, LocalDate end) throws IOException {
        ExchangeRatePairDto result = query(base, quote, start, end);
        String name = base + "_" + quote;
        String basis = "即期";
        if ("CASH".equals(result.basis())) {
            String other = "KRW".equals(base) ? quote : base;
            basis = "TWD".equals(other) ? "韓圓現金" : "韓圓現金與 " + other + " 即期";
        }
        String label = basis + (result.derived() ? "換算參考" : "參考");
        List<String> headers = List.of("日期", label + "買入 " + base, label + "賣出 " + base,
                "中間價（1 " + base + " 折合 " + quote + "）", "價差（" + quote + "）");
        List<List<Object>> rows = result.rates().stream()
                .map(r -> List.<Object>of(r.rateDate(), r.buyRate(), r.sellRate(), r.midRate(), r.spread())).toList();
        var table = new ExportDoc.Table(null, null, headers, true, false, true,
                List.of(Format.DATE, Format.NUM10, Format.NUM10, Format.NUM10, Format.NUM10), rows);
        var sheet = new ExportDoc.Sheet(name, List.of(table), headers.size());
        return new HistoryExport(excel.render(new ExportDoc(name, List.of(sheet))), name, start, end);
    }

    public ExchangeRatePairDto.Backfill backfill(String base, String quote) {
        LocalDate since = LocalDate.now(clock).minusYears(10);
        Map<String, Integer> counts = new HashMap<>();
        for (String currency : foreignCurrencies(base, quote)) {
            // 直接使用既有強制回補 port，保留服務錯誤與正常處理 0 筆的區別。
            Map<String, Object> result = external.backfillExchangeRateFrom(currency, since);
            if (result == null || !currency.equals(result.get("currency"))
                    || !(result.get("records") instanceof Integer count) || count < 0) {
                throw new IllegalStateException("匯率回補結果不完整");
            }
            counts.put(currency, count);
        }
        return new ExchangeRatePairDto.Backfill(counts);
    }

    private static List<String> foreignCurrencies(String base, String quote) {
        if (base == null || quote == null || !CURRENCIES.contains(base) || !CURRENCIES.contains(quote)
                || base.equals(quote)) {
            throw new IllegalArgumentException("請選擇兩種不同的支援幣別");
        }
        return List.of(base, quote).stream().filter(c -> !"TWD".equals(c)).toList();
    }

    private ExchangeRatePairDto query(String base, String quote, LocalDate start, LocalDate end) {
        List<String> currencies = foreignCurrencies(base, quote);
        if (start == null || end == null || start.isAfter(end)) {
            throw new IllegalArgumentException("請指定有效的起訖日期");
        }
        var rows = repository.findByCurrencyInAndRateDateBetweenOrderByCurrencyAscRateDateAsc(currencies, start, end);
        Map<LocalDate, Map<String, Prices>> byDate = new TreeMap<>();
        for (ExchangeRateHistory row : rows) {
            if (!eligible(row)) continue;
            byDate.computeIfAbsent(row.getRateDate(), ignored -> new HashMap<>())
                    .put(row.getCurrency(), new Prices(row.getBuyRate(), row.getSellRate()));
        }

        int midScale = "USD".equals(base) && "TWD".equals(quote) ? 4 : SCALE;
        List<Rate> rates = new ArrayList<>(byDate.size());
        byDate.forEach((day, prices) -> {
            Prices b = "TWD".equals(base) ? TWD : prices.get(base);
            Prices q = "TWD".equals(quote) ? TWD : prices.get(quote);
            if (b != null && q != null) rates.add(b.in(q, day, midScale));
        });
        return new ExchangeRatePairDto(base, quote, currencies.contains("KRW") ? "CASH" : "SPOT",
                !"TWD".equals(quote), rates, statistics(rates));
    }

    private static boolean eligible(ExchangeRateHistory row) {
        BigDecimal buy = row.getBuyRate(), sell = row.getSellRate();
        if (buy == null || sell == null || buy.signum() <= 0) return false;
        if ("USD".equals(row.getCurrency())) return buy.compareTo(sell) <= 0;
        String required = "KRW".equals(row.getCurrency()) ? "CASH" : "SPOT";
        return required.equals(row.getQuoteBasis()) && buy.compareTo(sell) < 0;
    }

    private record Prices(BigDecimal buy, BigDecimal sell) {
        Rate in(Prices quote, LocalDate day, int midScale) {
            // 買入基準幣時同時賣出報價幣。中間價取兩個未捨入中間價之比，公因數 2 抵消。
            BigDecimal bid = buy.divide(quote.sell, SCALE, HALF_UP);
            BigDecimal ask = sell.divide(quote.buy, SCALE, HALF_UP);
            BigDecimal mid = buy.add(sell).divide(quote.buy.add(quote.sell), midScale, HALF_UP);
            return new Rate(day, bid, ask, mid, ask.subtract(bid));
        }
    }

    private static Stats statistics(List<Rate> rates) {
        if (rates.isEmpty()) return null;
        Rate max = rates.getFirst(), min = max;
        BigDecimal total = BigDecimal.ZERO;
        for (Rate row : rates) {
            if (row.midRate().compareTo(max.midRate()) > 0) max = row;
            if (row.midRate().compareTo(min.midRate()) < 0) min = row;
            total = total.add(row.midRate());
        }
        return new Stats(max.midRate(), max.rateDate(), min.midRate(), min.rateDate(),
                total.divide(BigDecimal.valueOf(rates.size()), SCALE, HALF_UP), max.midRate().subtract(min.midRate()));
    }
}
