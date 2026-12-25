package com.steven.assets.externalmaterials.service.port;

import java.time.Duration;
import java.util.Map;

/** 殖利率、ETF 持股、股利、休市與股名查詢所用的文字傳輸；只負責取回內容，不解析也不快取。 */
public interface MarketDataTransportPort {
    record TextResponse(int statusCode, String body) {}

    /** 一般網頁式請求，逾時 20 秒。 */
    TextResponse getPage(String url) throws Exception;

    /** 指定逾時與額外標頭的請求；瀏覽器 User-Agent 由實作固定帶入。 */
    TextResponse get(String url, Duration timeout, Map<String, String> headers) throws Exception;

    /** FinMind 請求；權杖由實作帶入，未設定時不帶。 */
    TextResponse getFinMind(String url, Duration timeout) throws Exception;

    /** Yahoo chart 內容，只能用短 User-Agent。mergeErrorOutput 決定是否併入子程序的錯誤輸出。 */
    String fetchYahooChart(String url, boolean mergeErrorOutput) throws Exception;

    /** 全市場股名清單，逾時 25 秒。 */
    String fetchStockNameList(String url) throws Exception;

    /** 取得 Yahoo cookie 後回傳 getcrumb 的原始內容；是否採用由呼叫端判斷。 */
    String fetchYahooCrumb() throws Exception;

    /** 帶既有 Yahoo cookie 的請求。 */
    String fetchYahooWithCookie(String url) throws Exception;
}
