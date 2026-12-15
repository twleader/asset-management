package com.steven.assets.service;

import com.steven.assets.model.StockPriceHistory;
import com.steven.assets.repository.StockPriceHistoryRepository;
import com.steven.assets.service.PriceQueryService.DisplayPhase;
import com.steven.assets.service.PriceQueryService.DisplaySession;
import com.steven.assets.service.PriceQueryService.LivePrice;
import com.steven.assets.service.srpp.us.UsReportCalendar;
import com.steven.assets.service.srpp.us.UsReportProblem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/** Raw closing valuations for latest assets only. No technical series, vendor calls or cache writes. */
@Service
@RequiredArgsConstructor
class UsCompletedAssetValuation {
    private static final String MARKET = "美股";
    private final StockPriceHistoryRepository history;
    private final UsReportCalendar calendar;

    Optional<LivePrice> resolve(String code, DisplaySession session, Instant cutoff, Optional<LivePrice> displayed) {
        if (session.phase() != DisplayPhase.PREVIOUS_SESSION && session.phase() != DisplayPhase.AFTER_CLOSE)
            return displayed;
        LocalDate target = session.targetTradingDate();
        if (code == null || code.isBlank() || target == null || displayed.isEmpty()) return displayed;
        LivePrice cached = displayed.get();
        if (!code.equals(cached.stockCode()) || !MARKET.equals(cached.market())
                || !target.toString().equals(cached.tradingDate())
                || !("LIVE".equals(cached.quoteStatus()) || "PREVIOUS_CLOSE".equals(cached.quoteStatus())))
            return displayed;

        Instant close;
        try {
            if (!target.equals(calendar.valuationDate(MARKET, cutoff))) return displayed;
            close = calendar.session(target).close();
            if (cutoff.isBefore(target.atTime(18, 0).atZone(UsReportCalendar.NY).toInstant())) return displayed;
        } catch (UsReportProblem unknown) {
            return displayed;
        }
        return history.findByStockCodeAndMarketAndTradingDate(code, MARKET, target)
                .filter(row -> sameStock(row, code) && target.equals(row.getTradingDate()))
                .filter(row -> "NASDAQ_REDIS_CLOSE".equals(row.getCloseSource())
                        || "FINMIND_US_CLOSE".equals(row.getCloseSource()))
                .map(row -> toValuation(row, close))
                .or(() -> displayed);
    }

    private static boolean sameStock(StockPriceHistory row, String code) {
        return code.equals(row.getStockCode()) && MARKET.equals(row.getMarket())
                && row.getClosePrice() != null && row.getClosePrice().signum() > 0;
    }

    private LivePrice toValuation(StockPriceHistory row, Instant close) {
        String code = row.getStockCode();
        LocalDate day = row.getTradingDate();
        BigDecimal price = row.getClosePrice();
        BigDecimal prior = history.findPreviousPriceBefore(code, MARKET, day)
                .filter(p -> sameStock(p, code) && p.getTradingDate() != null && p.getTradingDate().isBefore(day))
                .map(StockPriceHistory::getClosePrice).orElse(null);
        BigDecimal change = prior == null ? null : price.subtract(prior);
        BigDecimal percent = prior == null ? null : change.movePointRight(2).divide(prior, 6, RoundingMode.HALF_UP);
        // History stores a trading date, never a retrieval time. Use the session boundary (including early closes).
        // A guarded end-of-session Redis snapshot is an estimate, not a verified exchange settlement.
        String status = "FINMIND_US_CLOSE".equals(row.getCloseSource()) ? "VERIFIED_CLOSE" : "CLOSE_FALLBACK";
        return new LivePrice(code, null, MARKET, price, prior, change, percent, null, null,
                row.getOpenPrice(), row.getHighPrice(), row.getLowPrice(), row.getVolume(), day.toString(),
                close.toString(), true, row.getCloseSource(), status);
    }
}
