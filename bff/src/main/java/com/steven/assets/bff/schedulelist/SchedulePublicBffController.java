package com.steven.assets.bff.schedulelist;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * ScheduleListView 專屬 BFF（「公開資訊」分組，Requirement 36）。
 *
 * <p>回傳系統所有自動排程的**人工維護靜態清單**。排程分屬三個服務：
 * {@code business-services}（38 個）、{@code external-materials-service}（46 個）與
 * {@code bff}（1 個；Requirement 143／Task 421 新增的 {@code NginxGatewayFailureLogTailer}，
 * 是 bff 服務有史以來第一個 {@code @Scheduled} 元件）。
 * 此頁為唯讀資訊展示，故不做跨服務反射探索、不入 DB、不設管理端點。
 *
 * <p><b>計數慣例：以 {@code @Scheduled} 方法計，一法一筆。</b>
 * （{@code TwClosurePoller}、台股官方收盤對帳、富邦股利同步與美股完成日資料補抓各為一法兩標、各併為一筆；Task 228 直接以 {@code grep '@Scheduled'} 逐檔核對重新校正此數，
 * 修正了 Task 228 之前既已存在、與此清單無關的計數漂移；Task 337 新增 {@code CommodityPricePoller} 的
 * 每分鐘即時報價與收盤後校正兩筆，各一法一筆，不套用一法兩標的合併規則）。
 *
 * <p><b>維護提醒：新增／調整任何 {@code @Scheduled} 時，務必同步更新下方 {@link #JOBS} 清單，避免與實際 cron 漂移。</b>
 * 已非「cron 皆為編譯期常數」——部分排程改為「每分鐘 tick ＋ 比對 DB 可設定時點」，
 * 此類**一律標「動態：依『X』頁設定」，不得寫死單一時間**（寫死即漂移：Task 191 把分析改為每分鐘 tick 後，
 * 此清單仍顯示 08:45 直到 Task 195 修正）：
 * <ul>
 *   <li>{@code MarketAnalysisScheduler} → {@code market_analysis_send_time}（「今日股市分析」頁可增減）</li>
 *   <li>{@code NewsPoller} → {@code crawler_schedule}（「爬蟲資訊查詢」頁可增減）</li>
 *   <li>{@code StockFundamentalPoller} → {@code crawler_schedule[crawler_key=fundamental]}</li>
 * </ul>
 * 每分鐘 tick 但時點屬 per-user 私人設定者（{@code ExportScheduleService}、
 * {@code TradingCalendarExportScheduleService}）則照列其實際 cron {@code 0 * * * * *}。
 *
 * <p>對照來源：
 * <ul>
 *   <li>business-services：IndexDailyRefreshScheduler、TreasuryYieldRefreshScheduler、HistoricalDataService、ExportScheduleService、
 *       TradingCalendarExportScheduleService、RealizedGainExportScheduleService、SnapshotDateRollScheduler、
 *       StockAlertService、MarketAnalysisScheduler、BackupService、FubonInventorySyncScheduler、
 *       FubonTradeSyncScheduler、FubonBankBalanceSyncScheduler（Requirement 128／Task 393）、
 *       FubonSettlementSyncScheduler（Requirement 129／Task 394）、
 *       FubonRealizedGainSyncScheduler（Requirement 130／Task 395）、
 *       ApiErrorLogRetentionScheduler（Task 417）、
 *       SrppDailyContextProducerScheduler、SrppContextRetentionScheduler（Requirement 163／Task 452）、
 *       SrppReportRetentionService（Task 707）</li>

 *   <li>external-materials-service：TwseIndexPoller、PricePoller、TaiexIndexPoller、TwClosurePoller、
 *       FundDividendPoller、NewsPoller、StockFundamentalPoller、KrStockPoller、FundNavPoller、DividendPersister、EtfDistributionSyncService、
 *       IntradayTickRefresher、HistoricalBackfillService、ExchangeRatePoller、ClosePersister、UsCompletedEvidenceRetry、
 *       UsValuationDerivationScheduler、CommodityPricePoller、EtfNavPoller、FubonIntradayPriceVolumeSyncService、
 *       FubonHistoricalDailyCandleSyncService、FubonIntradayTechnicalSyncService</li>
 *   <li>bff：NginxGatewayFailureLogTailer（Requirement 143／Task 421）</li>
 * </ul>
 *
 * <p>{@code CommodityPricePoller} 與 {@code EtfNavPoller} 為 Task 337 補入——前者是本次新增的
 * 兩筆（盤中即時報價／收盤後校正），後者是既有清單本就漏列的標的（與本任務無關的既有漂移，
 * 既然要動這段就順手清掉，不必另開任務）。
 */
@RestController
@RequestMapping("/api/bff/schedule-list")
public class SchedulePublicBffController {

    private static final String BUSINESS = "業務服務";
    private static final String EXTERNAL = "外部行情服務";
    private static final String GATEWAY = "BFF 閘道觀測服務";
    private static final String TPE = "Asia/Taipei";
    private static final String NYC = "America/New_York";
    private static final String LON = "Europe/London";

    /** 全系統排程清單（85 筆）。順序刻意先業務服務、再外部行情服務、再 BFF 閘道觀測服務，前端再依 category 分組。 */
    private static final List<ScheduledJobDto> JOBS = List.of(
            new ScheduledJobDto(BUSINESS, "資產快照", "每日台美股庫存歷史保存",
                    "每分鐘檢查權威交易日曆；各市場一般交易收盤六小時後保存每位使用者的系統庫存一次，台股19:30、美股紐約22:00（提前收盤日19:00），依市場交易日期歸檔，最多保留3.5年（42個曆月），過期每分鐘清理；清理不限交易日，無日曆或跨當地午夜不補造歷史",
                    "每分鐘檢查；交易日收盤後6小時保存一次", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資料維護", "股利canonical投影",
                    "CanonicalDividendProjectionPoller.poll：每輪最多100股，只讀已保存股利證據更新canonical投影；DIVIDEND_CANONICAL_PROJECTION_ENABLED預設false，未驗證事件維持未知，不外抓、不發布投資報告",
                    "每60秒（啟用後；失敗backoff）", "fixedDelay=60000", TPE),
            new ScheduledJobDto(BUSINESS, "SRPP", "SRPP 美股不可變報告計算包發布",
                    "America/New_York 交易日 09:35–10:45且regular session內，每分鐘只讀既有正式資產、完整美股雷達與持久行情；同交易更新各consumer美股觀察及發布不可變包。GET不觸發計算或寫入，缺移轉狀態不當空帳",
                    "每分鐘（美東交易日09:35–10:45，依srpp.us-report-producer-cron可配置）", "0 * * * * *", NYC),
            new ScheduledJobDto(BUSINESS, "SRPP", "富邦官方委託與庫存不可變來源",
                    "先驗 cached 台股日曆與 ACTIVE configured owner，只在 09:00–14:00 單飛唯讀官方委託及庫存；完整成功空集合才是所選富邦帳號零掛單，最新失敗不回退舊成功，GET 不觸發同步",
                    "每分鐘（交易日 09:00–14:00，依 fubon.srpp-source-cron 可配置；另受「富邦證 API」頁排程開關控制，預設關閉）", "0 * * * * *", TPE),
            // ===== business-services（33）=====
            new ScheduledJobDto(BUSINESS, "SRPP", "SRPP 不可變報告計算包發布",
                    "每 60 秒短 tick 先讀 cached 交易日曆；交易日 09:05–12:00 處理 09:05、12:00–14:00 處理 12:00；來源晚到、restart 與來源 revision 變動時原子發布新包，同輸入不重算。GET 純讀且不觸發 producer",
                    "每 60 秒（交易日 09:05–14:00，依 srpp.report-producer-cron 可配置）", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資產快照", "最新快照釘定當日",
                    "檢查每位使用者的最新快照；非未來快照釘為當日並重算資產，讓即時股價覆蓋生效。"
                            + "推進日期時同步更新美元匯率、股票市值與配息率，"
                            + "同時移除處理日已到的台幣／外幣在途款，開機時補跑。未填日期、未到期、歷史及未來快照不清除",
                    "每日 00:05", "0 5 0 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資料清理", "警示觸發紀錄清理",
                    "清理 30 天前的股票警示觸發紀錄",
                    "每日 04:00", "0 0 4 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資料清理", "API 錯誤紀錄清理",
                    "清理超過 30 天的開放 API 與富邦證 API 錯誤紀錄；不提供手動清除入口",
                    "每日 03:15", "0 15 3 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "今日股市分析", "今日股市分析產生",
                    "每分鐘比對啟用中的寄送時間，命中即由 AI 判斷當日台股走向並產生分析；每個時段各重跑一次並各寄一封（限台股交易日，颱風假／假日不寄）；執行時間可於「今日股市分析」頁增減（Requirement 31）",
                    "動態：依「今日股市分析」頁設定（預設 08:45）", "動態（market_analysis_send_time）", TPE),
            new ScheduledJobDto(BUSINESS, "今日股市分析", "分析批次收尾輪詢",
                    "定期撈在製的 Batch API 批次，批次完成後把結果落庫",
                    "每 90 秒（啟動後延遲 60 秒）", "fixedDelay=90s, initialDelay=60s", ""),
            new ScheduledJobDto(BUSINESS, "股票警示", "警示通知派送",
                    "每 60 秒派送已觸發但尚未通知的股票警示",
                    "每 60 秒", "fixedDelay=60s", ""),
            new ScheduledJobDto(BUSINESS, "交易雷達", "雷達通知派送",
                    "每 2 秒檢查交易雷達通知佇列並派送待處理通知",
                    "每 2 秒（啟動後延遲 2 秒）", "fixedDelay=2s, initialDelay=2s", ""),
            new ScheduledJobDto(BUSINESS, "大盤指數", "櫃買／海外 code-keyed 指數日線回補",
                    "各國大盤指數收盤後全量回補日線（TPEX＋8 檔海外指數＋SP500TR＋TWSE 報酬指數增量）；回補完成後驗收美股指數是否已追上最近一個已完成美股交易日，未追上者逐檔留下 WARN",
                    "每日 07:00（週二~六）", "0 0 7 * * TUE-SAT", TPE),
            new ScheduledJobDto(BUSINESS, "大盤指數", "美股指數日線落後補救檢查",
                    "檢查美股指數（道瓊／標普500／那斯達克／費半／SP500TR）日線是否落後最近一個已完成美股交易日（與交易雷達同一把尺），涵蓋 07:00 全量回補時來源尚未發布當日 bar 的情形；只回補確實落後的那幾檔，已追上則不對外部來源發任何請求",
                    "每日 09:00、12:00（週二~六）", "0 0 9,12 * * TUE-SAT", TPE),
            new ScheduledJobDto(BUSINESS, "美債殖利率", "官方殖利率曲線刷新",
                    "美股收盤後抓美國財政部官方 3M／5Y／10Y／30Y 完整 curve；官方失敗或 partial 時才以 Yahoo 四 ticker 整批 fallback",
                    "每日 07:00（週二~六）", "0 0 7 * * TUE-SAT", TPE),
            new ScheduledJobDto(BUSINESS, "資產匯出", "每日匯出排程檢查",
                    "每分鐘依序檢查歷年資產頁的多筆獨立排程，各自使用時間、名稱、輸出目錄與同步設定。本機同時產出 JSON 與 Excel 兩份（主檔名相同），同名同目錄同日覆寫。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "交易日曆", "交易日曆每日匯出排程檢查",
                    "每分鐘檢查各使用者的交易日曆自動匯出設定，執行時會為今年與明年各自在本機同時產出 JSON 與 Excel 兩份（主檔名相同），共四檔。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "已實現損益匯出", "每日匯出排程檢查",
                    "每分鐘依序檢查已實現損益頁的多筆獨立排程，各自使用時間、名稱、輸出目錄與同步設定。本機同時產出 JSON 與 Excel 兩份（主檔名相同），同名同目錄同日覆寫。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "油價金價匯出", "每日匯出排程檢查",
                    "每分鐘依序檢查油價金價頁的多筆獨立排程，各自使用時間、名稱、資料範圍、輸出目錄與同步設定。本機同時產出 JSON 與 Excel 兩份（主檔名相同），同名同目錄同日覆寫。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "匯率查詢匯出（USD/TWD）", "每日匯出排程檢查",
                    "每分鐘依序檢查匯率查詢頁的多筆獨立排程，固定匯出美元兌台幣，各自使用時間、名稱、資料範圍、輸出目錄與同步設定。本機同時產出 JSON 與 Excel 兩份（主檔名相同），同名同目錄同日覆寫。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "大盤指數匯出", "每日匯出排程檢查",
                    "每分鐘檢查各使用者的大盤指數日線自動匯出設定；每筆排程可複選指數，每個指數在本機指定目錄同時產出 JSON 與 Excel 兩份（主檔名相同，欄位為開高低收＋四條均線＋成交股數／成交金額）。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資料備份", "每日備份（台股收盤後）",
                    "台股交易日收盤後 2 小時備份資料庫至 daily/",
                    "交易日 15:30", "0 30 15 * * MON-FRI", TPE),
            new ScheduledJobDto(BUSINESS, "資料備份", "每日備份（美股收盤後）",
                    "美股收盤後 2 小時（台北 07:00）備份資料庫至 daily/",
                    "每日 07:00（週二~六）", "0 0 7 * * TUE-SAT", TPE),
            new ScheduledJobDto(BUSINESS, "資料備份", "每週備份",
                    "每週日備份資料庫至 weekly/",
                    "每週日 05:00", "0 0 5 * * SUN", TPE),
            new ScheduledJobDto(BUSINESS, "資料清理", "AI 判斷流程90天紀錄清理",
                    "按台北報告日期保留今天及前89天；啟動時與每日午夜分批清除過期流程，每輪最多20批、每批500次執行。主機背景收集器獨立於投資排程",
                    "每日 00:00（另於啟動時補清）", "0 0 0 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "資料清理", "歷史資料清理",
                    "刪除 10 年前的股價與匯率歷史",
                    "交易日 17:30", "0 30 17 * * MON-FRI", TPE),
            new ScheduledJobDto(BUSINESS, "交易雷達匯出", "每日匯出排程檢查",
                    "每分鐘檢查各使用者設定的多個交易雷達匯出時間點，命中執行時間即先回補台股即時行情、由背景重算一次雷達並寫入快照，再以當日快照於本機指定目錄同時產出 JSON 與 Excel 兩份（主檔名相同）。台股休市日不產檔。啟用 Google Drive 同步後只上傳 JSON",
                    "動態：依「今日交易雷達」頁設定的多個時間點", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "交易紀錄匯出", "每日匯出排程檢查",
                    "每分鐘檢查各使用者的多筆交易紀錄自動匯出排程。依每筆設定的時間在本機指定目錄同時產出 JSON 與 Excel 兩份（主檔名相同）。啟用 Google Drive 同步後只上傳 JSON",
                    "每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦台股現股庫存同步",
                    "以隔離的富邦官方 Linux SDK 唯讀對帳 configured admin 現股庫存，交易日內只局部替換最新快照的富邦台股持股",
                    "交易日 09:05–13:35 每 30 分鐘", "0 5,35 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦台股成交紀錄同步",
                    "以隔離的富邦官方 Linux SDK 唯讀查詢 configured admin 當日成交紀錄，新增系統尚未記錄的交易到交易紀錄，以富邦成交序號防止重複新增，不覆寫既有紀錄",
                    "交易日 09:00–14:00 每 30 分鐘，共 11 輪", "0 0,30 9-13 * * MON-FRI；0 0 14 * * MON-FRI", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦 ETF 成分股持股同步",
                    "以隔離的富邦官方 Linux SDK 唯讀查詢今日交易雷達範圍內的台股 ETF 成分股持股明細，"
                            + "交易日 08:50／15:30 全量同步；ApplicationReady missing-only 補齊尚無成功資料及 failure retry。"
                            + "正規化成分與來源日期落地保存供股票分析讀取，需啟用 ETF 同步設定，不影響券商端任何狀態",
                    "交易日 08:50、15:30", "0 50 8 * * MON-FRI；0 30 15 * * MON-FRI", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦交割銀行餘額同步",
                    "以隔離的富邦官方 Linux SDK 唯讀查詢 configured admin 交割銀行帳戶餘額，僅覆寫最新快照裡既有台北富邦銀行證券戶／TWD金額與快照總額；零值照寫，缺列、重複或非TWD均fail closed，同一交易提交",
                    "每日 08:00／09:20／14:20／22:00", "0 0 8 * * * / 0 20 9 * * * / 0 20 14 * * * / 0 0 22 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦應收付交割金額同步",
                    "以隔離的富邦官方 Linux SDK 唯讀投影 3d 回傳的 future、nonzero TWD transit 在途款為買股待付款／賣股待收款；非富邦官方完整結算窗口。僅接受真正 boolean accountBindingExplicit=true、SDK_RANGE_3D_RETURNED_ROWS 與 reason=null；相同 target 略過，僅缺少或不同時建立／更新",
                    "每日 08:00／13:45／19:30／22:00", "0 0 8 * * * / 0 45 13 * * * / 0 30 19 * * * / 0 0 22 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "券商庫存", "富邦已實現損益同步",
                    "以隔離的富邦官方 Linux SDK 唯讀將回報淨損益映射為調節成本基礎，非原始取得成本或完整 ledger（完整成交帳）；僅接受真正 boolean accountBindingExplicit=true。手動等價（manual-equivalence）與 source-idempotency 保護會略過相同資料，僅缺少對應 occurrence 時新增，絕不覆寫既有紀錄",
                    "每日 08:00／13:45／19:30／22:00", "0 0 8 * * * / 0 45 13 * * * / 0 30 19 * * * / 0 0 22 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "SRPP 共用計算結果", "SRPP 共用計算結果 producer",
                    "全天（含週末）每 5 分鐘預先續期當年度台股交易日曆快取；台股交易日 09:05–13:55 另對已登錄規則包 × 有快照的 ACTIVE 帳號凍結來源、計算並發布不可變 package（Requirement 163）。規則包 registry 為空時不做任何計算",
                    "每 5 分鐘（產生僅限交易日 09:05–13:55）", "0 */5 * * * *", TPE),
            new ScheduledJobDto(BUSINESS, "SRPP 共用計算結果", "SRPP package 保留期清理",
                    "刪除交易日早於保留天數（預設 7 天）的 SRPP package 與其凍結來源；不刪規則包 registry 與 owner key",
                    "每日 03:25", "0 25 3 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "SRPP 共用計算結果", "SRPP 報告計算保留期清理",
                    "台股與美股報告計算包各保留最近 10 個交易日；仍被引用、含有效建議預留或無法驗證的報告不刪除",
                    "啟動及每日 03:35", "0 35 3 * * *", TPE),
            new ScheduledJobDto(BUSINESS, "SRPP 日報", "SRPP 日報寄送收據保留期清理",
                    "只刪除已 SENT 且超過保留期的 SMTP 寄送收據；不寄信、不重送、不碰任何券商或交易資料",
                    "每日 03:17", "0 17 3 * * *", TPE),

            // ===== external-materials-service（46）=====
            new ScheduledJobDto(EXTERNAL, "即時行情", "富邦已完成分鐘 K 線同步",
                    "交易日 09:00≤時間<13:30，只查雷達台股最多30碼，每分鐘輪轉最多5碼；"
                            + "排除當前與尾棒，完成分鐘與最新採集證據同批入庫，供短線買進保守確認，不下單",
                    "交易日盤中每分鐘", "0 * 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "資料保留", "富邦分鐘 K 線固定一年清理",
                    "啟動及每日清除台北當日往回一個曆年前的分鐘 K 與採集 metadata；"
                            + "每批最多10000筆、每輪最多120秒，不刪日 K、帳務或舊雲端備份",
                    "啟動及每日 00:10", "0 10 0 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "資料保留", "富邦分鐘 K 線清理續作",
                    "只有前次清理未完成或失敗才繼續固定一年清理，每輪最多120秒並禁止重疊",
                    "每分鐘第30秒（僅有待清理資料）", "30 * * * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "富邦個股即時推播訂閱更新",
                    "Normal mode aggregates 僅採實際成交與微秒時間，盤中只訂閱今日交易雷達台股，最多 300 檔；"
                            + "清單每 30 秒更新，lease 最長 120 秒，以訂閱確認及心跳驗證健康；成交先寫盤中 DB 再更新 Redis，停用／離開盤中／日曆未知即撤銷，不使用試撮或覆寫官方收盤",
                    "交易日盤中即時；訂閱清單每 30 秒更新", "fixedDelay=30000ms（訂閱清單）", TPE),
            new ScheduledJobDto(EXTERNAL, "股利", "富邦除權息現金股利證據同步",
                    "日期批次取得、只處理雷達交集，經既有股利證據 store 保存 PARTIAL 現金股利證據；"
                            + "未包含減資／未核實配股金額，不因不完整回應取消既有事件",
                    "每天 09:00／13:30", "0 0 9 * * *；0 30 13 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "富邦日技術指標快取同步",
                    "只處理今日交易雷達台股，以 KDJ(9,3,3)／MACD(12,26,9)／BB(20) 寫獨立 Redis cache；"
                            + "各組依來源日期驗證、最長 7 天，不改本地技術計算或雷達評分",
                    "交易日 13:40", "0 40 13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "富邦個股盤中技術指標快取同步",
                    "需同時啟用 FUBON_ENABLED 與盤中技術 feature flag，且 SDK READY、台股交易日及 09:00–13:30 時段 gate 通過；"
                            + "每輪使用有效 FubonRadarScope.current(30)，依 Redis cursor round-robin，volume 同步啟用時最多 5 檔、否則最多 10 檔；"
                            + "每檔固定六次 1 分／5 分 KDJ、MACD、BB 官方唯讀查詢，含重試共用每分鐘 60 次 actual-start 閘門，完整 bundle 原子寫獨立 Redis cache，request path 不外呼、不改評分或動作",
                    "交易日 09:00–13:30 每分鐘（gate 後）", "0 * 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "富邦個股當日分價量同步",
                    "交易日盤中每分鐘只查今日交易雷達台股，最多 30 檔；strict normalized OK／NO_DATA 快照只寫專用 Redis，"
                            + "交易雷達 request path 只讀同日新鮮快取，絕不現場呼叫富邦或寫 PostgreSQL",
                    "交易日 09:00–13:30 每分鐘", "0 * * * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "富邦個股歷史日K線同步",
                    "交易日 15:35 只查今日交易雷達台股，最多 30 檔；固定取今日含前 365 天的 366 日 K，"
                            + "immutable PostgreSQL fact 先提交，再 guarded 投影本地收盤，可信官方收盤永不覆寫",
                    "交易日 15:35", "0 35 15 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "台股個股即時價（盤中）",
                    "盤中每 10 秒處理今日交易雷達台股（最新持股 ∪ 觀察清單，排除 0000）；啟用成交推播且完成當前連線初始化後健康時停止重複查價，啟動／重連／異常按每檔最少 60 秒、每輪最多 40 檔補抓；五檔由獨立有限額 worker 更新，推播停用時維持富邦證券 API→TWSE MIS→Yahoo 價格輪詢，寫入盤中 DB 與 Redis；大盤另行處理",
                    "交易日 09:00–13:30 每 10 秒", "*/10 * 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "台股大盤即時點位（盤中）",
                    "盤中每 2 分鐘更新台股大盤（0000）即時點位至 Redis（來源 Yahoo ^TWII 5 分 K）；這是獨立大盤節拍，交易雷達台股個股即時價為每 10 秒，標的與來源皆不同（Task 228）",
                    "交易日 09:00–13:30 每 2 分鐘", "0 0/2 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "美股即時價（盤中）",
                    "盤中每分鐘同時查詢 Nasdaq、CNBC 與 Yahoo，採成交時間較新的合格報價更新 Redis；較舊的成交不覆蓋較新的",
                    "交易日 09:30–16:00 每分鐘", "0 * 9-16 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "即時行情", "英股即時價（盤中）",
                    "盤中每 2 分鐘更新英股即時價至 Redis",
                    "交易日 08:00–16:00 每 2 分鐘", "0 0/2 8-16 * * MON-FRI", LON),
            new ScheduledJobDto(EXTERNAL, "即時行情", "台股分時收尾",
                    "收盤後把台股當日分時 tick 收尾補齊",
                    "交易日 14:00", "0 0 14 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "即時行情", "美股分時收尾",
                    "收盤後把美股當日分時 tick 收尾補齊",
                    "交易日 16:05", "0 5 16 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "即時行情", "英股分時收尾",
                    "收盤後把英股當日分時 tick 收尾補齊",
                    "交易日 17:00", "0 0 17 * * MON-FRI", LON),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "台股官方收盤對帳",
                    "以 TWSE MI_INDEX 與 TPEx 日收盤全市場資料寫入可稽核的官方收盤，缺漏時於午後重試",
                    "交易日 14:05、15:35、17:35", "0 5 14 * * MON-FRI；0 35 15,17 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "台股收盤缺漏補抓",
                    "16:00 僅用 FinMind 補官方來源仍缺漏的台股標的，不覆寫已完成列",
                    "交易日 16:00", "0 0 16 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "美股收盤價落庫",
                    "把 Redis 美股收盤價 dump 進 DB",
                    "交易日 16:02", "0 2 16 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "美股收盤價校正",
                    "用 FinMind 校正並覆寫美股當日收盤價",
                    "交易日 18:00", "0 0 18 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "美股完成日資料補抓",
                    "依美東 18:00 與交易日曆選取最近完成日，僅補尚未通過核對的 VOO 六來源與美股持倉價基（每輪最多 32 檔），不改寫即時行情",
                    "台北週一至週五 08:40、11:40、13:15", "0 40 8,11 * * MON-FRI；0 15 13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "英股收盤價落庫",
                    "把 Redis 英股收盤價 dump 進 DB",
                    "交易日 16:32", "0 32 16 * * MON-FRI", LON),
            new ScheduledJobDto(EXTERNAL, "收盤落庫", "英股收盤價校正",
                    "用 Yahoo Finance 校正並覆寫英股當日收盤價",
                    "交易日 17:00", "0 0 17 * * MON-FRI", LON),
            new ScheduledJobDto(EXTERNAL, "大盤指數", "台股加權指數刷新（午後）",
                    "台股收盤後刷新加權指數（開高低收 ＋ 成交股數／成交金額）",
                    "交易日 14:00", "0 0 14 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "大盤指數", "台股加權指數刷新（傍晚）",
                    "收盤後 3.5 小時再刷新一次，給 TWSE 月報多點時間發佈（開高低收 ＋ 成交股數／成交金額）",
                    "交易日 17:00", "0 0 17 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "大盤指數", "台股加權指數刷新（隔日補抓）",
                    "隔日早盤前最後一次 catch-up（開高低收 ＋ 成交股數／成交金額）",
                    "每日 08:30（週二~六）", "0 30 8 * * TUE-SAT", TPE),
            new ScheduledJobDto(EXTERNAL, "匯率", "即期匯率（盤中）",
                    "盤中每 5 分鐘抓美元、日圓、人民幣及其他追蹤幣別的即期匯率（不含韓圓）。台銀優先，失敗改兆豐銀行，僅美元可再採用 Yahoo 中間價",
                    "交易日 09:00–15:55 每 5 分鐘", "0 0/5 9-15 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "匯率", "USD/TWD 即時牌告（2 秒）",
                    "全天每 2 秒 tick；只在台銀營業日 09:00–15:30／16:30–23:00，或兆豐營業日 09:00–15:30 與 16:30 至次一營業日 08:00 依序抓取，銀行皆失敗才用 Yahoo；single-flight 且只寫兩個 Redis live key，不寫歷史 DB",
                    "全天每 2 秒 tick（各銀行交易時段內外呼）", "*/2 * * * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "匯率", "匯率收盤補抓",
                    "收盤後從 FinMind 回補匯率，日圓與人民幣重抓近五天即期價，韓圓重抓近五天現金價",
                    "交易日 17:00", "0 0 17 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "油價金價", "油金價每日回補",
                    "每日補 WTI／布蘭特原油／COMEX 黃金前一交易日收盤（紐約收盤落在台北前一夜）",
                    "每日 06:30（週日不跑）", "0 30 6 * * MON-SAT", TPE),
            new ScheduledJobDto(EXTERNAL, "油價金價", "盤中即時報價",
                    "交易時段內每分鐘更新 WTI／布蘭特／COMEX 黃金即時價至 Redis（非交易時段不外呼）",
                    "每分鐘", "0 * * * * *", NYC),
            new ScheduledJobDto(EXTERNAL, "油價金價", "收盤後校正",
                    "收盤後 5 分鐘取回當盤收盤價寫入日線表，並回看 5 天讓結算價修訂落地",
                    "交易日 17:05", "0 5 17 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "ETF淨值", "台股 ETF 淨值折溢價",
                    "盤中每 2 分鐘以一個證交所全市場 ETF 彙整檔 request，取即時預估淨值與折溢價寫入 Redis（Task 214／349）",
                    "交易日 09:01–13:29 每 2 分鐘", "0 1/2 9-13 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "ETF淨值", "台股 ETF 淨值收盤後補抓",
                    "投信約 17:00 更新當日淨值，收盤後再抓一次，使 etf_nav_history 當日值為收盤折溢價（Task 215）",
                    "交易日 17:30", "0 30 17 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "ETF淨值", "美股 ETF 淨值折溢價",
                    "美股收盤後逐檔取 Yahoo navPrice 與同時點市價算折溢價（淨值一天僅公告一次）",
                    "交易日 18:30", "0 30 18 * * MON-FRI", NYC),
            new ScheduledJobDto(EXTERNAL, "基金", "基金淨值回補",
                    "每日抓取所有基金淨值（NAV）",
                    "每日 09:00", "0 0 9 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "基金", "基金配息回補",
                    "每日抓取所有基金配息",
                    "每日 09:05", "0 5 9 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "股利", "股票配息同步",
                    "每交易日同步股票配息資料入庫",
                    "交易日 17:00", "0 0 17 * * MON-FRI", TPE),
            new ScheduledJobDto(EXTERNAL, "股利", "股票配息配額缺口補抓",
                    "DividendPersister.retryPendingQuota：僅重試先前已授權的股利quota缺口；memory佇列最多2000股、24小時，"
                            + "每輪最多10股，尊重FinMind共享退避；空佇列或未到期零HTTP/DB，不新增投資、報告或寄信排程",
                    "每60秒技術檢查", "fixedDelay=60000", TPE),
            new ScheduledJobDto(EXTERNAL, "股利", "證交所 ETF 收益分配發放日同步",
                    "一次取得證交所整批 ETF 收益分配公告，只保存系統已收錄台股的日期，用來補現金股利發放日；"
                            + "啟動後也執行一次，失敗不重試，不改變金額、除息日或撤回判斷",
                    "每天 17:20", "0 20 17 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "ETF 透視", "ETF 透視成份股回補",
                    "每日重算 ETF 透視前 10 大成份股，並補齊持有美股完成日及有界歷史缺欄",
                    "每日 18:30", "0 30 18 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "財經新聞", "財經新聞抓取",
                    "每分鐘第 2 秒檢查「爬蟲資訊查詢」頁設定的時間，符合時抓取財經新聞並產出公開資訊快照。"
                            + "預設開機時也會抓取，維護日可略過開機抓取。"
                            + "每輪在本機設定資料夾同時產出 JSON 與 Excel 兩份（主檔名相同）。啟用 Google Drive 同步後只上傳 JSON"
                            + "，同步失敗不影響本機檔與入庫。"
                            + "亦可於「爬蟲資訊查詢」頁按「立即匯出」（只重產檔案）或「立即抓取並匯出」"
                            + "（完整跑一輪）手動觸發（Requirement 63）",
                    "動態：依「爬蟲資訊查詢」頁設定（預設 08:20 / 11:30 / 18:00）", "動態（crawler_schedule）", TPE),
            new ScheduledJobDto(EXTERNAL, "個股基本面", "個股基本面與產業營收",
                    "先使用已入庫的 public_info_* 公開資訊作為質性證據，再依交易所→Yahoo→玩股網→FinMind 固定順序補齊持股與觀察個股的財報、估值與產業營收觀測；雷達請求只讀本地資料，不會現場抓外網",
                    "動態：依 crawler_schedule 設定（預設 15:30）", "動態（crawler_schedule:fundamental）", TPE),
            new ScheduledJobDto(EXTERNAL, "個股基本面", "美股歷史估值序列推導",
                    "先無條件重抓已入庫美股標的的 SEC EDGAR 官方季報（繞過既有 coverage 短路，否則放寬後的舊季別永遠補不進來），再由已入庫季報與收盤價逐交易日推導 PE／PB／殖利率並以 SEC_DERIVED 落地（Requirement 74）；預設只補缺口，但一律重算最近 30 個交易日（收盤價會被 18:00 ET 的 FinMind 校正覆寫），每股基準變動點後移時整段刪除重寫。時點必須晚於美股收盤校正（冬令時＝台北 07:00），故不得再往前調",
                    "每日 07:30（週二~六）", "0 30 7 * * TUE-SAT", TPE),
            new ScheduledJobDto(EXTERNAL, "韓股", "韓股參考個股抓取",
                    "每日抓取韓國三星電子／SK 海力士收盤，供公開資訊韓股快照（KOSPI 另讀既有海外指數）",
                    "每日 16:00", "0 0 16 * * *", TPE),
            new ScheduledJobDto(EXTERNAL, "台股休市偵測", "台股臨時休市偵測",
                    "開盤前每 15 分鐘偵測颱風／臨時休市，於 09:00 開盤前生效",
                    "交易日 05:00–07:00 每 15 分鐘", "0 0/15 5-6 * * MON-FRI；0 0 7 * * MON-FRI", TPE),

            // ===== bff（1）=====
            new ScheduledJobDto(GATEWAY, "API 錯誤紀錄", "Nginx gateway 錯誤擷取",
                    "定期讀取 Nginx 錯誤 log，比對既有 14 條白名單路由後寫入 API 錯誤紀錄",
                    "每 15 秒", "fixedDelay=15000ms", "")
    );

    /** GET /api/bff/schedule-list —— 回傳全系統排程清單（85 筆靜態資料）。 */
    @GetMapping
    public List<ScheduledJobDto> list() {
        return JOBS;
    }
}
