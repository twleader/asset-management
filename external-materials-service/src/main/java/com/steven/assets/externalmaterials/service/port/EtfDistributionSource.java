package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.DividendData.DividendEvent;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 證交所 ETF 分配收益公告的整批來源，只用來補現金發放日。 */
public interface EtfDistributionSource {
    /** 不得包含 TWSE 或 TPEX 字樣，既有查詢以這兩個字樣判定最高權威。 */
    String PROVIDER = "EXCHANGE_ETF_DISTRIBUTION";

    /** 一次呼叫只發一個請求；整批無法驗證時拋出例外，不回傳部分結果。 */
    Distributions fetch(LocalDate from, LocalDate to);

    /**
     * @param eventsByCode 區間內有合格列的代號。清單為空代表公告仍在，但沒有可採用的發放日，
     *                     保存後可讓舊觀測不再被視為最新。
     */
    record Distributions(String sourceUrl, Map<String, List<DividendEvent>> eventsByCode) {}
}
