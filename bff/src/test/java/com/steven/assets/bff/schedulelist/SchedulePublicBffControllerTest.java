package com.steven.assets.bff.schedulelist;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 排程列表頁的說明文字守門（Requirement 55 / Task 272）。
 *
 * <p>Task 292 新增一個基本面排程；其餘既有項目不移除。表內任一含輸出格式的
 * {@code description} 仍必須保持雙格式真實描述。
 *
 * <p>「不動 {@code @Scheduled} ⇒ {@code JOBS} 不必動」這個推論在本專案已被否決過一次
 * （Requirement 48／Task 260：交易雷達那一筆的 description 在改了匯出行為後變成假的）。
 */
class SchedulePublicBffControllerTest {

    /** 透過公開查詢方法取清單（JOBS 是 private static，刻意不用反射）。 */
    private static List<ScheduledJobDto> jobs() {
        return new SchedulePublicBffController().list();
    }

    @Test
    @DisplayName("排程清單完整列出 38 個業務、46 個外部行情與 1 個 BFF 閘道觀測工作")
    void 項目數正確() {
        assertThat(jobs()).hasSize(85);
        assertThat(jobs()).filteredOn(j -> "業務服務".equals(j.service())).hasSize(38);
        assertThat(jobs()).filteredOn(j -> "外部行情服務".equals(j.service())).hasSize(46);
        assertThat(jobs()).filteredOn(j -> "BFF 閘道觀測服務".equals(j.service())).hasSize(1);
    }

    @Test void newsPollerChecksDynamicScheduleAwayFromMinuteBoundary() {
        assertThat(jobs()).filteredOn(j -> "財經新聞抓取".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.cron()).isEqualTo("動態（crawler_schedule）");
            assertThat(job.schedule()).contains("爬蟲資訊查詢", "預設 08:20 / 11:30 / 18:00");
            assertThat(job.description()).contains("每分鐘第 2 秒檢查", "維護日可略過開機抓取");
        });
    }

    @Test void usCompletedRetryShowsAllTaipeiTimesAsOneJob() {
        assertThat(jobs()).filteredOn(j -> "美股完成日資料補抓".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.cron()).isEqualTo("0 40 8,11 * * MON-FRI；0 15 13 * * MON-FRI");
            assertThat(job.description()).contains("美東 18:00", "VOO", "32 檔", "不改寫即時行情");
        });
    }

    @Test void usLiveQuotesRunEveryMinuteWhileUkStaysAtTwoMinutes() {
        assertThat(jobs()).filteredOn(j -> "美股即時價（盤中）".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.cron()).isEqualTo("0 * 9-16 * * MON-FRI");
            assertThat(job.zone()).isEqualTo("America/New_York");
            assertThat(job.schedule()).isEqualTo("交易日 09:30–16:00 每分鐘");
            assertThat(job.description()).contains("Nasdaq", "CNBC", "Yahoo");
        });
        assertThat(jobs()).filteredOn(j -> "英股即時價（盤中）".equals(j.name())).singleElement()
                .satisfies(job -> assertThat(job.cron()).isEqualTo("0 0/2 8-16 * * MON-FRI"));
    }

    @Test void dailyInventoryDescribesMarketClosePlusSixHoursAndBoundedHistory() {
        assertThat(jobs()).filteredOn(j -> "每日台美股庫存歷史保存".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.cron()).isEqualTo("0 * * * * *");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.description()).contains("19:30", "22:00", "19:00", "3.5年", "42個曆月", "過期每分鐘清理", "清理不限交易日", "交易日期", "不補造歷史");
            assertThat(job.description()).doesNotContain("5.5年", "66個曆月");
        });
    }

    @Test void dividendQuotaRetryIsBoundedTechnicalMaintenanceOnly() {
        assertThat(jobs()).filteredOn(j->"股票配息配額缺口補抓".equals(j.name())).singleElement().satisfies(job->{
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.cron()).isEqualTo("fixedDelay=60000");
            assertThat(job.description()).contains("DividendPersister.retryPendingQuota", "2000", "24小時", "最多10股", "零HTTP/DB", "不新增投資");
        });
    }

    @Test void etfDistributionSyncRunsDailyAndOnlySuppliesPaymentDates() {
        assertThat(jobs()).filteredOn(j -> "證交所 ETF 收益分配發放日同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.category()).isEqualTo("股利");
            assertThat(job.schedule()).isEqualTo("每天 17:20");
            assertThat(job.cron()).isEqualTo("0 20 17 * * *");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.description()).contains("整批", "啟動後", "發放日", "不改變金額");
        });
    }

    @Test void canonicalDividendProjectionIsGatedTechnicalMaintenance(){
        assertThat(jobs()).filteredOn(j->"股利canonical投影".equals(j.name())).singleElement().satisfies(job->{
            assertThat(job.cron()).isEqualTo("fixedDelay=60000");
            assertThat(job.description()).contains("CanonicalDividendProjectionPoller.poll","最多100股","預設false","不外抓");
        });
    }

    @Test
    void aiFlowRetentionIsTechnicalBackendCleanupAndNotInvestmentControl() {
        assertThat(jobs()).filteredOn(j -> "AI 判斷流程90天紀錄清理".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("業務服務");
            assertThat(job.category()).isEqualTo("資料清理");
            assertThat(job.cron()).isEqualTo("0 0 0 * * *");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.description()).contains("前89天", "20批", "500", "獨立於投資排程");
        });
    }

    @Test
    void officialSourceShowsGatedReadOnlyMinuteTick() {
        assertThat(jobs()).filteredOn(j -> "富邦官方委託與庫存不可變來源".equals(j.name()))
            .singleElement().satisfies(job -> {
                assertThat(job.cron()).isEqualTo("0 * * * * *");
                assertThat(job.zone()).isEqualTo("Asia/Taipei");
                assertThat(job.description()).contains("cached", "09:00", "14:00", "最新失敗", "GET 不觸發");
            });
    }

    @Test
    void reportProducerShowsActualMinuteTickAndWindows() {
        assertThat(jobs()).filteredOn(j -> "SRPP 不可變報告計算包發布".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.cron()).isEqualTo("0 * * * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("cached", "09:05", "12:00", "14:00", "GET 純讀");
                });
    }

    @Test
    void srpp報告計算保留期清理顯示啟動與每日0335() {
        assertThat(jobs()).filteredOn(j -> "SRPP 報告計算保留期清理".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("SRPP 共用計算結果");
                    assertThat(job.schedule()).isEqualTo("啟動及每日 03:35");
                    assertThat(job.cron()).isEqualTo("0 35 3 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("10 個交易日", "不刪除");
                });
    }

    @Test
    void srpp日報收據清理必須顯示實際0317節拍() {
        assertThat(jobs()).filteredOn(j -> "SRPP 日報寄送收據保留期清理".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.schedule()).isEqualTo("每日 03:17");
                    assertThat(job.cron()).isEqualTo("0 17 3 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                });
    }

    @Test
    @DisplayName("最新快照沿用每日 00:05，說明同步涵蓋在途款到期移除與開機補跑（Task 448）")
    void 最新快照與在途款到期移除共用排程() {
        assertThat(jobs()).filteredOn(j -> "最新快照釘定當日".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.schedule()).isEqualTo("每日 00:05");
                    assertThat(job.cron()).isEqualTo("0 5 0 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("最新快照", "非未來快照", "重算資產",
                            "推進日期時同步更新美元匯率、股票市值與配息率",
                            "處理日已到", "台幣／外幣在途款", "開機時補跑",
                            "未填日期、未到期、歷史及未來快照不清除");
                });
    }

    @Test
    @DisplayName("Task425 的分價量與日K各有唯一 external 排程，且不宣稱 request-time 外呼")
    void Task425富邦分價量與日K排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦個股當日分價量同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.cron()).isEqualTo("0 * * * * *");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.description()).contains("最多 30 檔", "Redis", "只讀", "絕不現場呼叫富邦");
        });
        assertThat(jobs()).filteredOn(j -> "富邦個股歷史日K線同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.cron()).isEqualTo("0 35 15 * * MON-FRI");
            assertThat(job.schedule()).isEqualTo("交易日 15:35");
            assertThat(job.description()).contains("366 日 K", "immutable PostgreSQL fact", "可信官方收盤永不覆寫");
        });
    }

    @Test
    @DisplayName("Task461 盤中技術排程列出每分鐘觸發、時段／範圍 gate 與實際 SDK starts 上限")
    void 富邦盤中技術指標同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦個股盤中技術指標快取同步".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.service()).isEqualTo("外部行情服務");
                    assertThat(job.category()).isEqualTo("即時行情");
                    assertThat(job.schedule()).isEqualTo("交易日 09:00–13:30 每分鐘（gate 後）");
                    assertThat(job.cron()).isEqualTo("0 * 9-13 * * MON-FRI");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("FUBON_ENABLED", "SDK READY", "09:00–13:30",
                            "FubonRadarScope.current(30)", "round-robin", "最多 5 檔", "最多 10 檔",
                            "六次", "60 次 actual-start", "原子寫獨立 Redis", "request path 不外呼",
                            "不改評分或動作");
                });
    }

    @Test
    @DisplayName("API 錯誤紀錄每日保留清理的 cron 與不可手動清除語意同步實作")
    void api錯誤紀錄保留清理契約() {
        assertThat(jobs()).filteredOn(j -> "API 錯誤紀錄清理".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("資料清理");
                    assertThat(job.schedule()).isEqualTo("每日 03:15");
                    assertThat(job.cron()).isEqualTo("0 15 3 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("30 天", "不提供手動清除");
                });
    }

    @Test
    @DisplayName("富邦 ETF 成分股持股同步精確登錄雙 cron、啟動補缺與唯讀語意（Task 422）")
    void 富邦ETF成分股持股同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦 ETF 成分股持股同步".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("券商庫存");
                    assertThat(job.cron()).isEqualTo("0 50 8 * * MON-FRI；0 30 15 * * MON-FRI");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.schedule()).isEqualTo("交易日 08:50、15:30");
                    assertThat(job.description()).contains("唯讀", "今日交易雷達", "交易日 08:50／15:30 全量同步",
                            "ApplicationReady", "missing-only", "failure retry", "不影響券商端任何狀態");
                });
    }

    @Test
    @DisplayName("富邦庫存同步精確登錄 cron、時區與內網唯讀語意")
    void 富邦庫存同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦台股現股庫存同步".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.cron()).isEqualTo("0 5,35 9-13 * * MON-FRI");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("唯讀", "局部替換", "configured admin");
                });
    }

    @Test
    @DisplayName("富邦交割銀行餘額同步精確登錄四個固定時段、時區與唯讀語意（Requirement 152／Task 434）")
    void 富邦交割銀行餘額同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦交割銀行餘額同步".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("券商庫存");
                    assertThat(job.cron()).isEqualTo(
                            "0 0 8 * * * / 0 20 9 * * * / 0 20 14 * * * / 0 0 22 * * *");
                    assertThat(job.schedule()).isEqualTo("每日 08:00／09:20／14:20／22:00");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("唯讀", "configured admin", "既有台北富邦銀行證券戶／TWD",
                            "零值照寫", "缺列、重複或非TWD均fail closed")
                            .doesNotContain("台幣活存");
                });
    }

    @Test
    @DisplayName("富邦應收付交割金額同步精確登錄四個固定時段、時區與嚴格在途投影語意（Requirement 129／Task 394）")
    void 富邦應收付交割金額同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦應收付交割金額同步".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("券商庫存");
                    assertThat(job.cron()).isEqualTo(
                            "0 0 8 * * * / 0 45 13 * * * / 0 30 19 * * * / 0 0 22 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("唯讀", "3d", "future、nonzero TWD transit", "買股待付款／賣股待收款",
                                    "非富邦官方完整結算窗口", "accountBindingExplicit=true", "SDK_RANGE_3D_RETURNED_ROWS", "reason=null",
                                    "相同 target", "缺少或不同時建立／更新")
                            .doesNotContain("啟用");
                });
    }

    @Test
    @DisplayName("富邦已實現損益同步精確登錄四個固定時段、時區與調節成本／冪等語意（Requirement 130／Task 395）")
    void 富邦已實現損益同步排程契約() {
        assertThat(jobs()).filteredOn(j -> "富邦已實現損益同步".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.category()).isEqualTo("券商庫存");
                    assertThat(job.cron()).isEqualTo(
                            "0 0 8 * * * / 0 45 13 * * * / 0 30 19 * * * / 0 0 22 * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("唯讀", "調節成本基礎", "非原始取得成本或完整 ledger",
                                    "accountBindingExplicit=true", "手動等價", "manual-equivalence", "source-idempotency", "略過相同資料",
                                    "缺少對應 occurrence 時新增", "絕不覆寫既有紀錄")
                            .doesNotContain("啟用");
                });
    }

    @Test
    @DisplayName("美股歷史估值推導為台北週二至週六 07:30，且說明載明必須晚於美股收盤校正（Task 334）")
    void 美股歷史估值推導排程契約() {
        assertThat(jobs()).filteredOn(j -> "美股歷史估值序列推導".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("外部行情服務");
                    assertThat(job.cron()).isEqualTo("0 30 7 * * TUE-SAT");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    // 07:30 是硬約束（冬令時只剩 30 分鐘餘裕），說明漏了它就會有人「順手」往前調。
                    assertThat(job.description()).contains("SEC_DERIVED", "重算最近 30 個交易日", "台北 07:00");
                });
    }

    @Test
    @DisplayName("美股指數日線落後補救檢查為台北週二至週六 09:00／12:00，且不暗示檢查 TPEX（Task 346）")
    void 美股指數落後補救檢查契約() {
        assertThat(jobs()).filteredOn(j -> "美股指數日線落後補救檢查".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.cron()).isEqualTo("0 0 9,12 * * TUE-SAT");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("只回補確實落後");
                    assertThat(job.description()).doesNotContain("TPEX");
                });
    }

    @Test
    @DisplayName("台股個股與全量 code-keyed 回補文案精確反映十秒與 TPEX 範圍")
    void 台股個股與全量回補契約() {
        assertThat(jobs()).filteredOn(j -> "台股個股即時價（盤中）".equals(j.name()))
                .singleElement().satisfies(job -> {
                    assertThat(job.schedule()).isEqualTo("交易日 09:00–13:30 每 10 秒");
                    assertThat(job.cron()).isEqualTo("*/10 * 9-13 * * MON-FRI");
                    assertThat(job.description()).contains("富邦證券 API", "TWSE MIS", "Yahoo", "Redis");
                });
        assertThat(jobs()).filteredOn(j -> "櫃買／海外 code-keyed 指數日線回補".equals(j.name()))
                .singleElement().satisfies(job ->
                        assertThat(job.description()).contains("TPEX＋8 檔海外指數＋SP500TR＋TWSE 報酬指數增量"));
    }

    @Test
    @DisplayName("台股 ETF 淨值折溢價與股價錯開，每兩分鐘只打一個全市場 request（Task 349）")
    void 台股ETF淨值折溢價排程契約() {
        assertThat(jobs()).filteredOn(j -> "台股 ETF 淨值折溢價".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("外部行情服務");
                    assertThat(job.category()).isEqualTo("ETF淨值");
                    assertThat(job.name()).isEqualTo("台股 ETF 淨值折溢價");
                    assertThat(job.description()).isEqualTo(
                            "盤中每 2 分鐘以一個證交所全市場 ETF 彙整檔 request，取即時預估淨值與折溢價寫入 Redis（Task 214／349）");
                    assertThat(job.schedule()).isEqualTo("交易日 09:01–13:29 每 2 分鐘");
                    assertThat(job.cron()).isEqualTo("0 1/2 9-13 * * MON-FRI");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                });
    }

    @Test
    @DisplayName("USD/TWD 2 秒排程明列全天 tick、銀行時段、single-flight 與 Redis-only")
    void 美元台幣即時排程契約() {
        assertThat(jobs()).filteredOn(j -> "USD/TWD 即時牌告（2 秒）".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.cron()).isEqualTo("*/2 * * * * *");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.schedule()).contains("全天每 2 秒");
                    assertThat(job.description()).contains("台銀", "兆豐", "single-flight", "Redis", "不寫歷史 DB");
                });
    }

    @Test
    @DisplayName("Treasury 排程固定為台北週二至週六 07:00，且只新增一個 business job")
    void Treasury排程契約() {
        assertThat(jobs()).filteredOn(j -> "官方殖利率曲線刷新".equals(j.name()))
                .singleElement()
                .satisfies(job -> {
                    assertThat(job.service()).isEqualTo("業務服務");
                    assertThat(job.cron()).isEqualTo("0 0 7 * * TUE-SAT");
                    assertThat(job.zone()).isEqualTo("Asia/Taipei");
                    assertThat(job.description()).contains("官方").contains("整批 fallback");
                });
    }

    @Test
    @DisplayName("每一條含 Excel 的說明都必須帶上新措辭——不得用「不含舊字樣」當判準")
    void 含格式字樣的說明都已改寫() {
        // 直覺會想「把舊文案 grep 到 0」，但那永遠做不到：新措辭本身就含「產出 JSON 與 Excel」，
        // 任何鎖舊文案的樣式改完後都還是會命中。故判準改為「含格式字樣的那幾條，是否全部帶上新措辭」。
        List<ScheduledJobDto> offenders = jobs().stream()
                .filter(j -> j.description() != null
                        && (j.description().contains("Excel") || j.description().contains("公開資訊 JSON")))
                .filter(j -> !j.description().contains("同時產出 JSON 與 Excel 兩份"))
                .toList();
        assertThat(offenders)
                .as("這幾條的說明在雙格式落地後是假的：%s",
                        offenders.stream().map(ScheduledJobDto::name).toList())
                .isEmpty();
    }

    @Test
    void 九個報表排程都說明本機保留雙格式與雲端只同步JSON() {
        assertThat(jobs()).filteredOn(j -> "每日匯出排程檢查".equals(j.name())
                        || "交易日曆每日匯出排程檢查".equals(j.name()) || "財經新聞抓取".equals(j.name()))
                .hasSize(9)
                .allSatisfy(job -> assertThat(job.description())
                        .contains("本機", "同時產出 JSON 與 Excel 兩份", "啟用 Google Drive 同步後只上傳 JSON"));
    }

    @Test
    @DisplayName("交易日曆那一條不得再宣稱「以其格式（JSON／Excel）」——二選一已被拆掉")
    void 交易日曆不再宣稱二選一() {
        assertThat(jobs()).noneMatch(j -> j.description() != null
                && j.description().contains("以其格式（JSON／Excel）"));
    }

    @Test
    @DisplayName("交易日曆排程固定產出今年與明年各雙格式共四檔")
    void 交易日曆雙年度四檔契約() {
        assertThat(jobs()).filteredOn(j -> "交易日曆每日匯出排程檢查".equals(j.name()))
                .singleElement()
                .satisfies(job -> assertThat(job.description())
                        .contains("今年與明年", "同時產出 JSON 與 Excel 兩份", "共四檔")
                        .doesNotContain("當前年度交易日曆"));
    }
    @Test
    void 成交維持十一輪而庫存節拍不變() {
        assertThat(jobs()).filteredOn(j -> "富邦台股成交紀錄同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.cron()).isEqualTo("0 0,30 9-13 * * MON-FRI；0 0 14 * * MON-FRI");
            assertThat(job.schedule()).isEqualTo("交易日 09:00–14:00 每 30 分鐘，共 11 輪");
            assertThat(job.zone()).isEqualTo("Asia/Taipei");
        });
    }

    @Test
    void 新市場資料工作依服務歸屬及真實節拍登錄() {
        assertThat(jobs()).filteredOn(j -> "富邦除權息現金股利證據同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務"); assertThat(job.category()).isEqualTo("股利");
            assertThat(job.cron()).isEqualTo("0 0 9 * * *；0 30 13 * * *");
            assertThat(job.schedule()).isEqualTo("每天 09:00／13:30"); assertThat(job.zone()).isEqualTo("Asia/Taipei");
            assertThat(job.description()).contains("雷達交集", "PARTIAL", "未包含減資", "未核實配股金額");
        });
        assertThat(jobs()).filteredOn(j -> "富邦個股即時推播訂閱更新".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.cron()).isEqualTo("fixedDelay=30000ms（訂閱清單）");
            assertThat(job.schedule()).isEqualTo("交易日盤中即時；訂閱清單每 30 秒更新");
            assertThat(job.description()).contains("實際成交", "300 檔", "120 秒", "試撮");
        });
        assertThat(jobs()).filteredOn(j -> "富邦日技術指標快取同步".equals(j.name())).singleElement().satisfies(job -> {
            assertThat(job.service()).isEqualTo("外部行情服務");
            assertThat(job.cron()).isEqualTo("0 40 13 * * MON-FRI");
            assertThat(job.description()).contains("Redis cache", "最長 7 天", "不改本地技術計算");
        });
    }

}
