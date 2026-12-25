package com.steven.assets.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.steven.assets.model.Stock;
import com.steven.assets.model.StockAlert;
import com.steven.assets.model.StockAlertExportSetting;
import com.steven.assets.model.StockAlertTrigger;
import com.steven.assets.repository.StockAlertExportSettingRepository;
import com.steven.assets.repository.StockAlertRepository;
import com.steven.assets.repository.StockAlertTriggerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link StockAlertTriggerExportService} 單元測試（Requirement 54 / Task 254）。
 *
 * <p>這裡的每一條都對應一個「寫錯了不會有錯誤訊息、只會靜默出錯」的點：
 * <ul>
 *   <li><b>當日邊界用 {@code created_at} 而非 {@code triggered_at}</b>——寫反的話台北凌晨觸發的美股
 *       警示會被歸進前一天的檔案，檔名日期與內容日期分家</li>
 *   <li><b>owner 隔離</b>——{@code stock_alert_trigger} 沒掛 {@code @Filter}，漏了 owner 條件就是
 *       把所有人的觸發寫進每個人的檔案</li>
 *   <li><b>Drive 去抖的尾端補跑</b>——「只標記 pending 由已排入任務補跑」的壞寫法會讓當日最後一次
 *       觸發永遠不上 Drive，而「只呼叫一次 copyTo」那條測試在壞實作下也會通過</li>
 *   <li><b>被合併的那幾次不得碰兩個 Drive 狀態欄</b>——寫進去會覆蓋掉前一次真正成功的落點</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StockAlertTriggerExportTest {

    private static final ZoneId TW = ZoneId.of("Asia/Taipei");
    private static final long OWNER_A = 1L;
    private static final long OWNER_B = 2L;

    @Mock private StockAlertExportSettingRepository settingRepo;
    @Mock private StockAlertTriggerRepository triggerRepo;
    @Mock private StockAlertRepository alertRepo;
    @Mock private StockMasterService stockMasterService;
    @Mock private GdriveOutputSupport gdrive;

    @TempDir Path tmp;

    private StockAlertTriggerExportService service;
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @BeforeEach
    void setUp() {
        // 雙格式匯出（Task 272）：renderer 與雙檔落地元件一律注入真實實例，
        // 換成 mock 會讓「兩份檔真的被寫出來」完全驗不到。
        service = new StockAlertTriggerExportService(settingRepo, triggerRepo, alertRepo,
                stockMasterService, gdrive, mapper,
                new com.steven.assets.service.export.ExcelDocRenderer(),
                new com.steven.assets.service.export.DualFormatExportWriter(gdrive),
                tmp.toString());
        when(settingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(stockMasterService.resolveNameLocalOnly(any(), any())).thenReturn("台積電");
    }

    // ===== 254.10.4 未啟用時完全不做任何事 =====

    @Test
    void 未啟用時不查觸發也不產檔() {
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(
                setting(OWNER_A, false, false)));

        service.exportForTrigger(OWNER_A);

        verify(triggerRepo, never()).findByOwnerAndCreatedAtAfter(anyLong(), any());
        verify(gdrive, never()).syncQuietly(anyLong(), any(), any());
        assertThat(listJson()).isEmpty();
    }

    @Test
    void 查無設定列時不產檔() {
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.empty());

        service.exportForTrigger(OWNER_A);

        verify(triggerRepo, never()).findByOwnerAndCreatedAtAfter(anyLong(), any());
        assertThat(listJson()).isEmpty();
    }

    // ===== 256.6 滾動視窗（取代 t254 的「當日一檔」）=====

    @Test
    void 視窗起點為今日減兩天的零時且無上界() {
        LocalDate today = LocalDate.now(TW);
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        service.exportForTrigger(OWNER_A);

        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        verify(triggerRepo).findByOwnerAndCreatedAtAfter(eq(OWNER_A), since.capture());
        // 3 個台北日曆日＝今日 ＋ 前 2 日；刻意不是「now − 72 小時」（那會讓同一筆觸發隨匯出時刻忽隱忽現）
        assertThat(since.getValue()).isEqualTo(today.minusDays(2).atStartOfDay(TW).toInstant());
    }

    @Test
    void 跨台北午夜的同一個美股交易日觸發必須在同一個檔案() throws Exception {
        // 這是 t254「每日一檔」缺陷的探針：美股 09:30–16:00 ET ＝ 台北 21:30 → 隔日 04:00，
        // 舊設計會把同一個紐約交易日切成兩個檔（實測 VT/QQQ/VOO 進 D 日檔、AMZN 進 D+1 日檔）
        LocalDate today = LocalDate.now(TW);
        LocalDate nyTradingDay = today.minusDays(1);
        enabled(OWNER_A);
        StockAlertTrigger early = trigger(11L, 101L, null, "VOO", "美股",
                nyTradingDay.atTime(9, 40),              // 紐約 09:40
                today.minusDays(1).atTime(21, 40));      // 台北 D 日 21:40
        StockAlertTrigger late = trigger(12L, 102L, null, "AMZN", "美股",
                nyTradingDay.atTime(12, 0),              // 紐約 12:00（同一個交易日）
                today.atTime(0, 0));                     // 台北 D+1 日 00:00
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any()))
                .thenReturn(List.of(early, late));
        when(alertRepo.findById(101L)).thenReturn(Optional.of(alert(101L, OWNER_A, "PRICE_BELOW", "500")));
        when(alertRepo.findById(102L)).thenReturn(Optional.of(alert(102L, OWNER_A, "PRICE_BELOW", "150")));

        service.exportForTrigger(OWNER_A);

        JsonNode root = readJson(OWNER_A);
        assertThat(root.get("triggerCount").asInt()).isEqualTo(2);
        assertThat(root.get("triggers")).hasSize(2);
        assertThat(root.toString()).contains("VOO").contains("AMZN");
        // 兩筆的 triggeredAt 都是同一個紐約交易日，時區語意有標明
        for (JsonNode n : root.get("triggers")) {
            assertThat(n.get("triggeredAt").asText()).startsWith(nyTradingDay.toString());
            assertThat(n.get("triggeredAtZone").asText()).isEqualTo("America/New_York");
        }
    }

    @Test
    void 檔名不含日期且連續兩次匯出寫同一個檔() throws Exception {
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        service.exportForTrigger(OWNER_A);
        service.exportForTrigger(OWNER_A);

        // 固定單檔：不會因為跨日或多次匯出而長出第二個檔
        assertThat(listJson()).hasSize(1);
        assertThat(listJson().get(0).getFileName().toString()).isEqualTo("alert_triggers_1.json");
    }

    @Test
    void JSON含視窗資訊且不再有date欄位() throws Exception {
        LocalDate today = LocalDate.now(TW);
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        service.exportForTrigger(OWNER_A);

        JsonNode root = readJson(OWNER_A);
        assertThat(root.get("windowDays").asInt()).isEqualTo(3);
        assertThat(root.get("since").asText()).startsWith(today.minusDays(2).toString());
        // date 是「當日一檔」時代的欄位；固定單檔留著會誤導下游以為只含那一天
        assertThat(root.has("date")).isFalse();
    }

    // ===== 254.10.2 owner 隔離（查詢必須帶 owner，兩條 join 路徑都涵蓋） =====

    @Test
    void 查詢一律帶ownerId且各自寫進自己的檔名() throws Exception {
        LocalDate today = LocalDate.now(TW);
        enabled(OWNER_A);
        enabled(OWNER_B);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of(
                trigger(11L, 101L, null, "2330", "台股", today.atTime(10, 0), today.atTime(10, 0))));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_B), any())).thenReturn(List.of(
                trigger(22L, null, 201L, "00878", "台股", today.atTime(11, 0), today.atTime(11, 0))));
        when(alertRepo.findById(101L)).thenReturn(Optional.of(alert(101L, OWNER_A, "PRICE_BELOW", "900")));
        when(alertRepo.findByGroupIdOrderByDisplayOrderAsc(201L)).thenReturn(List.of(
                alert(301L, OWNER_B, "KD_BELOW", "15"), alert(302L, OWNER_B, "PRICE_BELOW", "20")));

        service.exportForTrigger(OWNER_A);
        service.exportForTrigger(OWNER_B);

        JsonNode a = readJson(OWNER_A);
        JsonNode b = readJson(OWNER_B);
        assertThat(a.get("triggers")).hasSize(1);
        assertThat(a.get("triggers").get(0).get("stockCode").asText()).isEqualTo("2330");
        assertThat(b.get("triggers")).hasSize(1);
        assertThat(b.get("triggers").get(0).get("stockCode").asText()).isEqualTo("00878");
        // A 的檔案不得含 B 的標的，反之亦然
        assertThat(a.toString()).doesNotContain("00878");
        assertThat(b.toString()).doesNotContain("2330");
    }

    // ===== 254.10.3 群組觸發的條件文案為合併 label =====

    @Test
    void 群組觸發的condition為成員以且串接的合併label() throws Exception {
        LocalDate today = LocalDate.now(TW);
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of(
                trigger(33L, null, 201L, "2330", "台股", today.atTime(10, 0), today.atTime(10, 0))));
        when(alertRepo.findByGroupIdOrderByDisplayOrderAsc(201L)).thenReturn(List.of(
                alert(301L, OWNER_A, "KD_BELOW", "15"), alert(302L, OWNER_A, "PRICE_BELOW", "900")));

        service.exportForTrigger(OWNER_A);

        JsonNode n = readJson(OWNER_A).get("triggers").get(0);
        assertThat(n.get("source").asText()).isEqualTo("GROUP");
        assertThat(n.get("alertId").isNull()).isTrue();
        assertThat(n.get("groupId").asLong()).isEqualTo(201L);
        // 分隔符字面值為「 且 」（前後各一個半形空白），與警示頁／觀察頁／email／補發四條路徑同源
        assertThat(n.get("condition").asText()).isEqualTo("K 值低於 15 且 股價低於 900");
    }

    // ===== 704.3 時間字串與 entity 改用 Instant 之前逐字相同 =====

    @Test
    void 時間字串維持市場當地與台北時間且沿用LocalDateTime的省略規則() throws Exception {
        enabled(OWNER_A);
        LocalDateTime[][] cases = {
                {LocalDateTime.of(2026, 7, 15, 9, 35), LocalDateTime.of(2026, 7, 15, 21, 35, 12, 123_456_000)},
                {LocalDateTime.of(2026, 1, 15, 16, 0), LocalDateTime.of(2026, 1, 16, 5, 5, 0, 120_000_000)},
        };
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of(
                trigger(1L, 101L, null, "VOO", "美股", cases[0][0], cases[0][1]),
                trigger(2L, 101L, null, "VOO", "美股", cases[1][0], cases[1][1])));
        when(alertRepo.findById(101L)).thenReturn(Optional.of(alert(101L, OWNER_A, "PRICE_BELOW", "500")));

        service.exportForTrigger(OWNER_A);

        JsonNode rows = readJson(OWNER_A).get("triggers");
        assertThat(rows.get(0).get("triggeredAt").asText()).isEqualTo("2026-07-15T09:35");
        assertThat(rows.get(0).get("createdAt").asText()).isEqualTo("2026-07-15T21:35:12.123456");
        assertThat(rows.get(1).get("triggeredAt").asText()).isEqualTo("2026-01-15T16:00");
        assertThat(rows.get(1).get("createdAt").asText()).isEqualTo("2026-01-16T05:05:00.120");
    }

    // ===== 254.10.7 JSON 形狀：數值為 number、指標不足為 null =====

    @Test
    void 數值輸出為number且指標不足時為null而非0() throws Exception {
        LocalDate today = LocalDate.now(TW);
        enabled(OWNER_A);
        StockAlertTrigger t = trigger(44L, 101L, null, "2330", "台股",
                today.atTime(10, 0), today.atTime(10, 0));
        t.setPrice(new BigDecimal("92.0000"));
        t.setQuarterlyMa(new BigDecimal("102.3200"));
        t.setMonthlyMa(null);   // 資料不足
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of(t));
        when(alertRepo.findById(101L)).thenReturn(Optional.of(alert(101L, OWNER_A, "PRICE_BELOW", "100")));

        service.exportForTrigger(OWNER_A);

        JsonNode n = readJson(OWNER_A).get("triggers").get(0);
        assertThat(n.get("price").isNumber()).isTrue();
        assertThat(n.get("price").decimalValue()).isEqualByComparingTo("92.0000");
        assertThat(n.get("quarterlyMa").isNumber()).isTrue();
        assertThat(n.get("monthlyMa").isNull()).isTrue();   // 不得以 0 或空字串充數
        assertThat(n.get("annualMa").isNull()).isTrue();
    }

    @Test
    void 當日無觸發時仍寫出合法JSON且triggers為空陣列() throws Exception {
        LocalDate today = LocalDate.now(TW);
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(
                setting(OWNER_A, false, false)));   // 刻意未啟用：run-now 不看 enabled
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        StockAlertTriggerExportService.ExportResult r = service.runNow(OWNER_A);

        assertThat(r.triggerCount()).isZero();
        JsonNode root = readJson(OWNER_A);
        assertThat(root.get("triggerCount").asInt()).isZero();
        assertThat(root.get("triggers").isArray()).isTrue();
        assertThat(root.get("triggers")).isEmpty();
    }

    // ===== 254.10.6 Drive 合併去抖 =====

    private void verifyJsonUploads(int calls) {
        var paths = ArgumentCaptor.forClass(Path.class);
        verify(gdrive, times(calls)).syncQuietly(eq(OWNER_A), eq("投資理財/資產管理"), paths.capture());
        assertThat(paths.getAllValues()).allSatisfy(path ->
                assertThat(path).isEqualTo(tmp.resolve("input/alert_triggers_1.json")).exists());
    }

    @Test
    void JSON寫入失敗時不排上傳也不改傳Excel() throws Exception {
        var setting = setting(OWNER_A, true, true);
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(setting));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        Files.createDirectories(tmp.resolve("input/alert_triggers_1.json"));

        var result = service.runNow(OWNER_A);
        assertThat(result.file()).isNull();
        assertThat(result.sizeBytes()).isZero();
        assertThat(result.xlsxFile()).exists();
        assertThat(result.gdriveStatus()).startsWith("json 略過");
        service.exportForTrigger(OWNER_A);
        assertThat(setting.getGdriveLastStatus()).startsWith("json 略過");
        verify(gdrive, never()).syncQuietly(anyLong(), any(), any());
    }

    @Test
    void 到期重查設定時不得誤傳新目錄內的舊JSON() throws Exception {
        var original = setting(OWNER_A, true, true);
        var changed = setting(OWNER_A, true, true);
        changed.setOutputSubpath("other");
        Files.writeString(Files.createDirectories(tmp.resolve("other")).resolve("alert_triggers_1.json"), "{}");
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(original))
                .thenReturn(Optional.of(original)).thenReturn(Optional.of(changed));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        service.exportForTrigger(OWNER_A);

        await().atMost(java.time.Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(changed.getGdriveLastStatus()).startsWith("json 略過"));
        verify(gdrive, never()).syncQuietly(anyLong(), any(), any());
    }

    @Test
    void 間隔內連續觸發只上傳一次() {
        enabled(OWNER_A, true);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.syncQuietly(anyLong(), any(), any()))
                .thenReturn(new GdriveOutputSupport.SyncResult("成功：x（1 bytes）", "GDriveOutput:x"));
        service.setDebounceIntervalMillis(3_000L);   // 拉長到足以涵蓋三次連續觸發

        service.exportForTrigger(OWNER_A);
        service.exportForTrigger(OWNER_A);
        service.exportForTrigger(OWNER_A);

        // 三次觸發合併成一次上傳（本機那三次都已即時寫完）
        await().atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> verifyJsonUploads(1));
    }

    @Test
    void 尾端補跑_最後一次觸發即使落在間隔內也必須上傳() {
        // 這條是「只標記 pending、由已排入任務完成後補跑」那個資料遺失寫法的唯一探針：
        // 壞實作下第二次觸發只會設 pending，而第一個任務早已結束，沒人回頭看它 → 只有 1 次 copyTo
        enabled(OWNER_A, true);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.syncQuietly(anyLong(), any(), any()))
                .thenReturn(new GdriveOutputSupport.SyncResult("成功：x（1 bytes）", "GDriveOutput:x"));
        service.setDebounceIntervalMillis(500L);

        service.exportForTrigger(OWNER_A);   // 立刻上傳（距上次上傳已超過間隔）
        await().atMost(java.time.Duration.ofSeconds(5))
                .untilAsserted(() -> verifyJsonUploads(1));

        service.exportForTrigger(OWNER_A);   // 落在間隔內，且此刻沒有任何執行中的任務
        await().atMost(java.time.Duration.ofSeconds(5))
                .untilAsserted(() -> verifyJsonUploads(2));
    }

    @Test
    void 被合併的那幾次不得碰兩個Drive狀態欄() {
        StockAlertExportSetting s = setting(OWNER_A, true, true);
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(s));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.syncQuietly(anyLong(), any(), any()))
                .thenReturn(new GdriveOutputSupport.SyncResult("成功：x（1 bytes）", "GDriveOutput:x"));
        service.setDebounceIntervalMillis(30_000L);

        // 第一次觸發：距上次上傳已超過間隔 → 立刻上傳（延遲 0），這一次寫狀態欄是正確的
        service.exportForTrigger(OWNER_A);
        await().atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(s.getGdriveLastStatus()).startsWith("json 成功："));
        verifyJsonUploads(1);

        // 擺一個哨兵值，代表「前一次真正成功的落點與時刻」
        Instant sentinel = Instant.parse("2026-07-28T12:30:00Z");
        s.setGdriveLastRunAt(sentinel);
        s.setGdriveLastStatus("成功：GDriveOutput:投資理財/資產管理/舊檔.json（12345 bytes）");

        // 第二次觸發落在間隔內 → 只排定、尚未上傳
        service.exportForTrigger(OWNER_A);

        // 被合併期間兩欄必須原封不動（寫「跳過」「失敗」或任何字樣都會覆蓋掉真正的成功紀錄）
        verifyJsonUploads(1);
        assertThat(s.getGdriveLastRunAt()).isEqualTo(sentinel);
        assertThat(s.getGdriveLastStatus()).contains("成功：").contains("舊檔.json");
    }

    // ===== 254.10.6.1 run-now 的路徑語意 =====

    @Test
    void runNow不看enabled且不套去抖() throws Exception {
        StockAlertExportSetting s = setting(OWNER_A, false, true);   // enabled=false，但 Drive 開著
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(s));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.syncQuietly(anyLong(), any(), any()))
                .thenReturn(new GdriveOutputSupport.SyncResult("成功：x（1 bytes）", "GDriveOutput:x"));
        service.setDebounceIntervalMillis(60_000L);

        StockAlertTriggerExportService.ExportResult r = service.runNow(OWNER_A);

        assertThat(r.file()).exists();
        assertThat(s.isEnabled()).isFalse();                       // run-now 不改變 enabled
        verifyJsonUploads(1);
        assertThat(r.gdrivePath()).isEqualTo("GDriveOutput:x");
        assertThat(r.gdriveStatus()).startsWith("json 成功：");
        assertThat(r.xlsxFile()).exists();
        assertThat(r.xlsxGdrivePath()).isNull();
    }

    @Test
    void runNow不更新去抖時鐘_按一次立即匯出不會讓觸發路徑靜默停一個間隔() {
        enabled(OWNER_A, true);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.syncQuietly(anyLong(), any(), any()))
                .thenReturn(new GdriveOutputSupport.SyncResult("成功：x（1 bytes）", "GDriveOutput:x"));
        service.setDebounceIntervalMillis(30_000L);

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.runNow(OWNER_A));
        service.exportForTrigger(OWNER_A);

        // run-now 那次不更新 lastUploadAt，故觸發路徑的排定延遲為 0、立刻上傳（共兩次）
        await().atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> verifyJsonUploads(2));
    }

    // ===== 254.10.5 匯出失敗不影響觸發本身 =====

    @Test
    void 匯出擲例外時exportForTrigger不回拋() {
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenThrow(new RuntimeException("DB 掛了"));

        // recordTrigger / recordGroupTrigger 依賴這一點：匯出失敗不得中止整輪檢查
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.exportForTrigger(OWNER_A));
    }

    @Test
    void 本機寫檔失敗時完全不上傳() {
        StockAlertExportSetting s = setting(OWNER_A, true, true);
        s.setOutputSubpath("nope/../../../etc");   // 跳脫基底 → resolveDir 擋下
        when(settingRepo.findByOwnerUserId(OWNER_A)).thenReturn(Optional.of(s));
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        when(gdrive.skipped(any())).thenReturn("跳過：本輪未產生本機檔案");

        service.exportForTrigger(OWNER_A);

        verify(gdrive, never()).syncQuietly(anyLong(), any(), any());   // 絕不上傳前一次的舊檔
        assertThat(s.getLastRunStatus()).startsWith("失敗：");
    }

    // ===== 輔助 =====

    private void enabled(long owner) {
        enabled(owner, false);
    }

    private void enabled(long owner, boolean gdrive) {
        when(settingRepo.findByOwnerUserId(owner)).thenReturn(Optional.of(setting(owner, true, gdrive)));
    }

    private static StockAlertExportSetting setting(long owner, boolean enabled, boolean gdriveEnabled) {
        return StockAlertExportSetting.builder()
                .ownerUserId(owner)
                .enabled(enabled)
                .outputSubpath("input")
                .gdriveEnabled(gdriveEnabled)
                .gdriveSubpath(gdriveEnabled ? "投資理財/資產管理" : null)
                .build();
    }

    /** triggeredAt 以該市場當地時間、createdAt 以台北時間指定，換成時刻後放入 entity。 */
    private static StockAlertTrigger trigger(Long id, Long alertId, Long groupId, String code, String market,
                                              LocalDateTime triggeredAt, LocalDateTime createdAt) {
        return StockAlertTrigger.builder()
                .id(id).alertId(alertId).groupId(groupId)
                .stockCode(code).market(market)
                .triggeredAt(triggeredAt.atZone(com.steven.assets.util.MarketZones.resolve(market)).toInstant())
                .createdAt(createdAt.atZone(TW).toInstant())
                .price(new BigDecimal("100.0000"))
                .build();
    }

    private static StockAlert alert(Long id, Long owner, String type, String threshold) {
        return StockAlert.builder()
                .id(id).ownerUserId(owner)
                .stockCode("2330").market("台股")
                .alertType(type).threshold(new BigDecimal(threshold))
                .build();
    }

    private List<Path> listJson() {
        try (var s = Files.walk(tmp)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".json")).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private JsonNode readJson(long owner) throws Exception {
        Path f = tmp.resolve("input").resolve("alert_triggers_" + owner + ".json");
        assertThat(f).exists();
        return mapper.readTree(Files.readString(f));
    }

    // ===== 雙格式（Requirement 55 / Task 272）=====

    @Test
    void 兩份都寫出且主檔名逐字元相同() throws Exception {
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any()))
                .thenReturn(List.of(trigger(1L, 10L, null, "2330", "TW",
                        LocalDateTime.now(), LocalDateTime.now())));

        service.exportForTrigger(OWNER_A);

        java.nio.file.Path json = tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".json");
        java.nio.file.Path xlsx = tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".xlsx");
        assertThat(json).exists();
        assertThat(xlsx).exists();
        String j = json.getFileName().toString();
        String x = xlsx.getFileName().toString();
        assertThat(j.substring(0, j.lastIndexOf('.')))
                .as("兩份主檔名必須逐字元相同").isEqualTo(x.substring(0, x.lastIndexOf('.')));
        List<String> names;
        try (var s = java.nio.file.Files.list(tmp.resolve("input"))) {
            names = s.map(f -> f.getFileName().toString()).toList();
        }
        assertThat(names).noneMatch(n -> n.endsWith(".tmp"));
    }

    @Test
    void xlsx的表頭由payload動態推導_不得硬編() throws Exception {
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any()))
                .thenReturn(List.of(trigger(1L, 10L, null, "2330", "TW",
                        LocalDateTime.now(), LocalDateTime.now())));

        service.exportForTrigger(OWNER_A);

        // 表頭必須逐欄對上 JSON 那一份 triggers[0] 的 key 順序——硬編一份清單的實作會在
        // Requirement 54 日後加欄位時靜默少一欄，而 JSON 有、Excel 沒有。
        var root = mapper.readTree(java.nio.file.Files.readAllBytes(
                tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".json")));
        List<String> jsonKeys = new java.util.ArrayList<>();
        root.get("triggers").get(0).fieldNames().forEachRemaining(jsonKeys::add);

        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                java.nio.file.Files.newInputStream(
                        tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".xlsx")))) {
            var sheet = wb.getSheet("警示觸發");
            assertThat((Object) sheet).isNotNull();
            // 版面：KvRow ＋ 空行 ＋ section 標題 ＋ 表頭列
            assertThat((Object) sheet.getRow(1)).as("空行不建 Row").isNull();
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo("觸發明細");
            var header = sheet.getRow(3);
            List<String> xlsxHeaders = new java.util.ArrayList<>();
            for (int i = 0; i < header.getLastCellNum(); i++) {
                xlsxHeaders.add(header.getCell(i).getStringCellValue());
            }
            assertThat(xlsxHeaders).containsExactlyElementsOf(jsonKeys);
            assertThat(sheet.getRow(4).getCell(xlsxHeaders.indexOf("stockCode")).getStringCellValue())
                    .isEqualTo("2330");
        }
    }

    @Test
    void 空觸發時仍產出含表頭的合法xlsx() throws Exception {
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        service.exportForTrigger(OWNER_A);

        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                java.nio.file.Files.newInputStream(
                        tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".xlsx")))) {
            var header = wb.getSheet("警示觸發").getRow(3);
            List<String> headers = new java.util.ArrayList<>();
            for (int i = 0; i < header.getLastCellNum(); i++) {
                headers.add(header.getCell(i).getStringCellValue());
            }
            // TRIGGER_FIELDS 是 buildPayload 欄位順序的第二份手寫副本；這條斷言是它漂移的唯一探針
            assertThat(headers).containsExactly(
                    "triggerId", "source", "alertId", "groupId", "stockCode", "stockName", "market",
                    "condition", "triggeredAt", "triggeredAtZone", "createdAt", "price",
                    "monthlyMa", "quarterlyMa", "annualMa", "kValue", "dValue");
        }
    }

    @Test
    void TRIGGER_FIELDS必須與buildPayload實際寫入的欄位一致() throws Exception {
        // 上一條驗的是「空觸發時的表頭」，這條驗它與**有資料時 payload 實際的 key 集合**相同——
        // 兩者分歧時空檔的表頭會與有資料的檔對不起來，而只看其中一條測試都是綠的。
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any()))
                .thenReturn(List.of(trigger(1L, 10L, null, "2330", "TW",
                        LocalDateTime.now(), LocalDateTime.now())));

        service.exportForTrigger(OWNER_A);

        var root = mapper.readTree(java.nio.file.Files.readAllBytes(
                tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".json")));
        List<String> jsonKeys = new java.util.ArrayList<>();
        root.get("triggers").get(0).fieldNames().forEachRemaining(jsonKeys::add);

        assertThat(jsonKeys).containsExactly(
                "triggerId", "source", "alertId", "groupId", "stockCode", "stockName", "market",
                "condition", "triggeredAt", "triggeredAtZone", "createdAt", "price",
                "monthlyMa", "quarterlyMa", "annualMa", "kValue", "dValue");
    }

    @Test
    void xlsx產檔失敗不得弄丟既有的JSON契約檔() throws Exception {
        // 本任務最大的風險：新加的 POI 產檔若擲例外沒被接住，會連 Requirement 54 的對外契約檔一起弄丟。
        // 用「xlsx 目標路徑被同名目錄占住」構造寫檔失敗（render 本身無法從外部注入失敗）。
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());
        java.nio.file.Files.createDirectories(tmp.resolve("input"));
        java.nio.file.Files.createDirectory(
                tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".xlsx"));

        assertThatCode(() -> service.exportForTrigger(OWNER_A)).doesNotThrowAnyException();

        java.nio.file.Path json = tmp.resolve("input").resolve("alert_triggers_" + OWNER_A + ".json");
        assertThat(json).as("JSON 是 SRPP／下游的契約檔，xlsx 壞掉不得影響它").exists();
        assertThat(mapper.readTree(java.nio.file.Files.readAllBytes(json)).has("triggers")).isTrue();
    }

    @Test
    void runNow回傳既有欄位指向json_xlsx走新增的三欄() throws Exception {
        enabled(OWNER_A);
        when(triggerRepo.findByOwnerAndCreatedAtAfter(eq(OWNER_A), any())).thenReturn(List.of());

        StockAlertTriggerExportService.ExportResult r = service.runNow(OWNER_A);

        // 與其餘八個匯出點相反：既有欄位維持指向 .json（本頁的對外契約）
        assertThat(r.file().getFileName().toString()).endsWith(".json");
        assertThat(r.sizeBytes()).isPositive();
        assertThat(r.xlsxFile().getFileName().toString()).endsWith(".xlsx");
        assertThat(r.xlsxSizeBytes()).isPositive();
    }
}
