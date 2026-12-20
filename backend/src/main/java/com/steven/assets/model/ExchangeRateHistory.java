package com.steven.assets.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * 台幣兌外幣匯率歷史
 */
@Entity
@Table(name = "exchange_rate_history", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"currency", "rate_date"})
})
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExchangeRateHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 幣別 (USD, EUR, ...) */
    @Column(nullable = false, length = 10)
    private String currency;

    @Column(nullable = false)
    private LocalDate rateDate;

    /** 銀行買入外幣，以台幣計價 */
    @Column(precision = 11, scale = 5)
    private BigDecimal buyRate;

    /** 銀行賣出外幣，以台幣計價 */
    @Column(precision = 11, scale = 5)
    private BigDecimal sellRate;

    /** 實際取得的牌價欄位。歷史未確認列為 null，美元來源憑證仍獨立驗證。 */
    @Column(name = "quote_basis", length = 8)
    private String quoteBasis;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_capture_id")
    private ExchangeRateSourceCapture sourceCapture;
    @Column(name = "source_member_sha256", length = 64)
    private String sourceMemberSha256;

    // PostgreSQL 擴位會替既有美元補上第五位零，保留原 API 及排程輸出的四位精度。
    @PostLoad
    void restoreUsdScale() {
        if ("USD".equals(currency)) {
            if (buyRate != null && buyRate.stripTrailingZeros().scale() <= 4) buyRate = buyRate.setScale(4);
            if (sellRate != null && sellRate.stripTrailingZeros().scale() <= 4) sellRate = sellRate.setScale(4);
        }
    }

    /** Audit member hash is an explicitly approved cryptographic receipt, not a financial derived metric. */
    @Transient public boolean isSpotBasisVerified() {
        return sourceCapture != null && sourceCapture.matchesAuthorityDate(currency,rateDate) && currency != null && rateDate != null
                && buyRate != null && sellRate != null && buyRate.signum() > 0 && sellRate.compareTo(buyRate) > 0
                && ExchangeRateSourceCapture.memberSha(sourceCapture.getSourceSha256(),currency,rateDate,buyRate,sellRate).equals(sourceMemberSha256);
    }
    @Transient public String getRateBasis() { return isSpotBasisVerified() ? "BANK_SPOT_SELLING" : "UNKNOWN"; }
    @Transient public String getSource() { return sourceCapture == null ? null : sourceCapture.getProvider(); }
    @Transient public String getSourceSha256() { return sourceCapture == null ? null : sourceCapture.getSourceSha256(); }
    @Transient public String getSourceUrl() { return sourceCapture == null ? null : sourceCapture.getSourceUrl(); }
    @Transient public java.time.Instant getFetchedAt() { return sourceCapture == null ? null : sourceCapture.getCapturedAt(); }
    public ExchangeRateHistory(Long id,String currency,LocalDate date,BigDecimal buy,BigDecimal sell) {
        this.id=id;this.currency=currency;this.rateDate=date;this.buyRate=buy;this.sellRate=sell;
    }

    /** 中間價 = (買入+賣出)/2，由欄位即時計算 */
    @Transient
    public BigDecimal getMidRate() {
        if (buyRate != null && sellRate != null) {
            return buyRate.add(sellRate).divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP);
        }
        if (buyRate != null) return buyRate;
        return sellRate;
    }

    /**
     * 外幣基金台幣估值匯率 = 即期買入（銀行買入外幣的價）。
     * 與銀行對帳單的「參考現值 / 配息」口徑一致：贖回 / 領息時銀行向你買回外幣，套用買入價。
     * 韓圓僅現金價，日圓、人民幣須明確為即期買價。其他幣別延續既有缺值行為。
     */
    @Transient
    public BigDecimal getFundValuationRate() {
        if ("KRW".equals(currency)) return null;
        if ("JPY".equals(currency) || "CNY".equals(currency)) {
            return "SPOT".equals(quoteBasis) && buyRate != null && buyRate.signum() > 0 ? buyRate : null;
        }
        return buyRate != null ? buyRate : getMidRate();
    }
}
