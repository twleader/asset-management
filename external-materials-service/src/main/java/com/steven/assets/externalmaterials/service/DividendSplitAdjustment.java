package com.steven.assets.externalmaterials.service;

import com.steven.assets.externalmaterials.model.marketdata.StockMarketData.DatedClose;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 把分割前的每股配息換算為目前的股數基準（Task 729）。
 *
 * <p>台股沒有可程式化存取的分割事件來源，故由收盤價跳空判定。大額股票股利同樣使股數倍增，一併換算。</p>
 */
final class DividendSplitAdjustment {

    /** 門檻與 business-services 的 DistributionAdjustedPriceService 相同。 */
    private static final double FORWARD_MIN = 2.0;
    private static final double REVERSE_MAX = 0.5;
    /** 與最接近整數的相對誤差在此以內才視為整數比例，吸收當日漲跌。 */
    private static final double INTEGER_TOLERANCE = 0.10;

    /** @param factor 生效後股數 ÷ 生效前股數 */
    private record BasisChange(LocalDate effectiveDate, double factor) {}

    private final List<BasisChange> changes;

    private DividendSplitAdjustment(List<BasisChange> changes) {
        this.changes = changes;
    }

    /** @param closesAsc 依交易日升冪的正收盤價 */
    static DividendSplitAdjustment fromCloses(List<DatedClose> closesAsc) {
        List<BasisChange> changes = new ArrayList<>();
        for (int i = 1; i < closesAsc.size(); i++) {
            DatedClose current = closesAsc.get(i);
            double ratio = closesAsc.get(i - 1).close().doubleValue() / current.close().doubleValue();
            if (ratio >= FORWARD_MIN) {
                changes.add(new BasisChange(current.date(), snapToInteger(ratio)));
            } else if (ratio <= REVERSE_MAX) {
                changes.add(new BasisChange(current.date(), 1 / snapToInteger(1 / ratio)));
            }
        }
        return new DividendSplitAdjustment(List.copyOf(changes));
    }

    /** 除息日當天已是新基準，故只換算嚴格早於生效日的配息。 */
    double toCurrentBasis(double cashPerShare, LocalDate exDividendDate) {
        double factor = 1;
        for (BasisChange change : changes) {
            if (exDividendDate.isBefore(change.effectiveDate())) factor *= change.factor();
        }
        return cashPerShare / factor;
    }

    private static double snapToInteger(double ratio) {
        double nearest = Math.rint(ratio);
        return Math.abs(ratio - nearest) / nearest <= INTEGER_TOLERANCE ? nearest : ratio;
    }
}
