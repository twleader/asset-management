package com.steven.assets.service;

import com.steven.assets.model.StockAlert;
import com.steven.assets.model.StockAlertGroup;
import com.steven.assets.model.StockAlertTrigger;
import com.steven.assets.repository.StockAlertGroupRecipientRepository;
import com.steven.assets.repository.StockAlertRecipientRepository;
import com.steven.assets.repository.StockAlertRepository;
import com.steven.assets.repository.StockAlertTriggerRepository;
import com.steven.assets.repository.StockRepository;
import com.steven.assets.repository.projection.AlertRecipientTarget;
import com.steven.assets.util.MarketZones;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 警示觸發通知 dispatcher（Requirement 23）。
 * StockAlertService.recordTrigger() 把觸發塞進 queue，本服務每 60 秒 flush 一次，
 * 同一輪內多筆觸發合併成單一 digest email。
 *
 * 失敗策略：任何階段（讀收件人 / 寄信）失敗一律 log.warn 不拋；queue 一律清空，
 * 即使無收件人或 email service disabled，避免 queue 無限長大。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AlertNotificationDispatcher {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    /** 單封 digest 內嵌圖片張數上限（每檔最多 2 張：年圖＋當日分時圖）；達上限後其餘檔僅文字，避免信件過大。 */
    private static final int MAX_CHARTS = 20;
    /** 收盤後仍允許寄送警示 email 的寬限分鐘數（容納 60s flush 延遲與 cron 採樣落後）。 */
    private static final int SEND_GRACE_MINUTES = 10;

    private final StockAlertRecipientRepository recipientLinkRepo;
    /** 複合條件群組的收件人 join（Task 253）：群組觸發走這一支，與單一警示的 recipientLinkRepo 平行存在。 */
    private final StockAlertGroupRecipientRepository groupRecipientRepo;
    private final EmailService emailService;
    /** 股名解析（Task 254 起收斂到 {@code StockMasterService.resolveNameLocalOnly}，與觸發匯出的 JSON 同源）。 */
    private final StockMasterService stockMasterService;
    private final StockAlertTriggerRepository triggerRepo;
    private final StockAlertRepository alertRepo;
    private final AlertChartRenderer chartRenderer;
    private final MarketDataService marketDataService;
    private final AlertCalendarInviteBuilder calendarInviteBuilder;

    private final ConcurrentLinkedQueue<PendingTrigger> queue = new ConcurrentLinkedQueue<>();

    public void enqueue(StockAlert alert, Instant triggeredAt, BigDecimal price,
                        BigDecimal monthlyMa, BigDecimal quarterlyMa, BigDecimal annualMa,
                        BigDecimal kValue, BigDecimal dValue) {
        try {
            String stockName = resolveStockName(alert.getStockCode(), alert.getMarket());
            queue.offer(new PendingTrigger(
                    alert.getId(),
                    null,               // 獨立單一條件：無群組
                    alert.getStockCode(),
                    alert.getMarket(),
                    stockName,
                    StockAlertService.buildLabel(alert),
                    alert.getPurpose(),
                    triggeredAt,
                    price,
                    monthlyMa,
                    quarterlyMa,
                    annualMa,
                    kValue,
                    dValue));
        } catch (Exception e) {
            log.warn("enqueue 警示通知失敗 alert {}: {}", alert.getId(), e.getMessage());
        }
    }

    /**
     * 複合條件群組觸發入列（Task 253），比照 {@link #enqueue}。
     *
     * <p>一次 AND 觸發只入列**一筆**（不是每個成員各一筆），故 {@code conditionLabel} 由呼叫端
     * （{@code StockAlertService.recordGroupTrigger}）以 {@code buildGroupLabel} 產生的合併文案傳入，
     * 本方法不自行串接 —— 警示頁 / 觀察頁 / email digest / 補發四條路徑共用同一份串接邏輯，
     * 任一端自己接一份就會與其他端分歧。
     *
     * <p>{@code alertId} 填 null、{@code groupId} 填群組 id，兩者恰好一個非空（與
     * {@code stock_alert_trigger} 的 {@code ck_sat_alert_xor_group} 同一不變式），
     * 下游 {@code groupByRecipient} 據此決定查哪一張 join 表。
     */
    public void enqueueGroup(StockAlertGroup group, String conditionLabel,
                             Instant triggeredAt, BigDecimal price,
                             BigDecimal monthlyMa, BigDecimal quarterlyMa, BigDecimal annualMa,
                             BigDecimal kValue, BigDecimal dValue) {
        try {
            String stockName = resolveStockName(group.getStockCode(), group.getMarket());
            queue.offer(new PendingTrigger(
                    null,               // 群組觸發：不掛任何單一警示 id
                    group.getId(),
                    group.getStockCode(),
                    group.getMarket(),
                    stockName,
                    conditionLabel,
                    group.getPurpose(),
                    triggeredAt,
                    price,
                    monthlyMa,
                    quarterlyMa,
                    annualMa,
                    kValue,
                    dValue));
        } catch (Exception e) {
            log.warn("enqueue 複合條件警示通知失敗 group {}: {}", group.getId(), e.getMessage());
        }
    }

    /** 每 60 秒 flush 一次，合併同期觸發成單封 digest。 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void flush() {
        List<PendingTrigger> batch = drain();
        if (batch.isEmpty()) return;

        // 寄送時段閘門：警示 email 僅於各市場「開盤 ~ 收盤後 10 分鐘」寄出。
        // 逐筆依其市場時區判定，盤外市場的觸發本輪丟棄（queue 已 drain 不回填；StockAlertTrigger
        // 歷史已落地，使用者可按「補發」重寄）。多市場混批時只寄仍在盤中的市場 —— 例：台股已收盤
        // 9 小時、美股 / 英股仍盤中時，本輪只寄美股 / 英股，台股丟棄。
        List<PendingTrigger> sendable = batch.stream()
                .filter(t -> withinSendWindow(t.market))
                .toList();
        if (sendable.size() < batch.size()) {
            log.info("盤外時段略過 {} 筆警示 email，本輪寄出 {} 筆", batch.size() - sendable.size(), sendable.size());
        }
        if (sendable.isEmpty()) return;

        if (!emailService.isEnabled()) {
            log.warn("EmailService disabled，丟棄 {} 筆警示通知", sendable.size());
            return;
        }

        // Task 125：以收件人為單位分組——每筆觸發只進「該警示選定且 active」的收件人，
        // 每位收件人各組一封僅含其訂閱觸發的 digest（單一收件人寄出，順帶保護彼此 email 隱私）。
        Map<Long, RecipientBatch> byRecipient = groupByRecipient(sendable);
        if (byRecipient.isEmpty()) {
            log.warn("本輪 {} 筆觸發無任何啟用收件人訂閱，丟棄", sendable.size());
            return;
        }

        Map<String, Optional<byte[]>> chartCache = new LinkedHashMap<>();   // "price|intraday "+stockKey → PNG，跨收件人共用避免重複 render
        for (RecipientBatch rb : byRecipient.values()) {
            AlertRecipientTarget target = rb.target();
            // Task 248：只有「開啟開關 ∩ Gmail 網域」的收件人夾帶日曆邀請；同一個布林也決定信末是否附停用說明
            boolean withCalendar = Boolean.TRUE.equals(target.addToCalendar())
                    && NotificationRecipientService.isGmail(target.email());
            DigestMail mail = buildDigest(rb.triggers(), chartCache, withCalendar);   // 同股票多條件合併成一筆，內嵌年圖＋當日分時圖
            String subject = String.format("[資產管理] 股票警示觸發 %d 筆", mail.stockCount());
            String ics = withCalendar ? buildInvite(target, subject, mail.calendarLines()) : null;
            emailService.sendHtml(List.of(target.email()), subject, mail.html(), mail.inlineImages(), ics);
        }
    }

    /** 組日曆邀請；失敗只 log.warn 回 null —— 日曆是加值，不能讓警示信因此寄不出去（Task 248）。 */
    private String buildInvite(AlertRecipientTarget target, String subject, List<String> lines) {
        try {
            return calendarInviteBuilder.build(emailService.resolveFrom(), target.email(), target.id(),
                    subject, lines, Instant.now());
        } catch (Exception e) {
            log.warn("組日曆邀請失敗（收件人 {}）：{}", target.id(), e.getMessage());
            return null;
        }
    }

    /** 一位收件人本輪要收的內容：收件人身分（id / email / 是否夾帶日曆）＋ 其訂閱的觸發清單。 */
    private record RecipientBatch(AlertRecipientTarget target, List<PendingTrigger> triggers) {}

    /**
     * 把觸發清單反轉成 {@code Map<收件人 id, 該收件人的內容>}（保留首次出現順序）。
     * 每筆觸發以其 {@code alertId}（獨立條件）或 {@code groupId}（複合條件群組，Task 253）
     * 查「選定 ∩ active」收件人；同一來源本輪多筆觸發以 cache 不重查。
     *
     * <p>Task 253 把 cache key 從 {@code Long} 改成**帶前綴的字串**（{@code "A" + alertId} /
     * {@code "G" + groupId}）：{@code stock_alert} 與 {@code stock_alert_group} 各自 BIGSERIAL，
     * id 值必然重疊，沿用裸 id 當 key 會讓 alert id = 5 與 group id = 5 互相污染收件人清單
     * ——寄錯人，且症狀隨兩表序號進度飄移、極難重現。
     *
     * <p>Task 248 把分組 key 從 email 字串改為 **recipientId**：{@code notification_recipient} 的唯一鍵是
     * 複合 {@code (owner_user_id, email)}，不同使用者可各自使用同一 email。以 email 為 key 時，兩個租戶
     * 各有同一 email 的收件人會被**合併進同一封信**（跨租戶內容混寄）；改用 id 後各租戶各寄一封。
     * 同租戶內 {@code (owner, email)} 唯一，故行為與封數皆不變。
     */
    private Map<Long, RecipientBatch> groupByRecipient(List<PendingTrigger> triggers) {
        Map<String, List<AlertRecipientTarget>> targetCache = new HashMap<>();
        LinkedHashMap<Long, RecipientBatch> byRecipient = new LinkedHashMap<>();
        for (PendingTrigger t : triggers) {
            for (AlertRecipientTarget target : targetCache.computeIfAbsent(cacheKey(t), k -> targetsFor(t))) {
                byRecipient.computeIfAbsent(target.id(), k -> new RecipientBatch(target, new ArrayList<>()))
                        .triggers().add(t);
            }
        }
        return byRecipient;
    }

    /** 收件人查詢的 cache key：前綴區分兩張 join 表，避免 alert id 與 group id 撞號（見 {@link #groupByRecipient}）。 */
    private static String cacheKey(PendingTrigger t) {
        return t.groupId != null ? "G" + t.groupId : "A" + t.alertId;
    }

    /**
     * 該筆觸發「選定 ∩ active=true」的收件人：群組觸發查 {@code stock_alert_group_recipient}，
     * 獨立條件查既有的 {@code stock_alert_recipient}。
     * 查詢失敗 / 兩個 id 皆為 null 時回空清單（不阻斷本輪其他收件人）。
     */
    private List<AlertRecipientTarget> targetsFor(PendingTrigger t) {
        try {
            if (t.groupId != null) return groupRecipientRepo.findActiveTargetsByGroupId(t.groupId);
            if (t.alertId == null) return List.of();
            return recipientLinkRepo.findActiveTargetsByAlertId(t.alertId);
        } catch (Exception e) {
            log.warn("查警示收件人失敗（alert {} / group {}）：{}", t.alertId, t.groupId, e.getMessage());
            return List.of();
        }
    }

    /**
     * 手動補發（觀察清單「補發」按鈕）：把指定市場「最後交易日」當天觸發的事件彙整成單封 digest 重寄（Task 128）。
     * 與自動 flush 共用 buildDigest（同格式），但不入 queue、不寫 cooldown —— 純手動全量重寄。
     *
     * @param market 限定補發的單一市場（台股 / 美股 / 英股，由觀察頁當前 tab 帶入）；null / 空白則 fallback
     *               全市場（`triggerRepo.findDistinctMarkets()`），向後相容直接打 API 全補的用法。
     */
    public ResendResult resendLastTradingDay(String market) {
        if (!emailService.isEnabled()) return new ResendResult(ResendStatus.EMAIL_DISABLED, 0, 0);

        List<String> markets = (market == null || market.isBlank())
                ? triggerRepo.findDistinctMarkets()
                : List.of(market);
        List<PendingTrigger> batch = new ArrayList<>();
        for (String m : markets) {
            LocalDate day = lastTradingDate(m);
            List<StockAlertTrigger> rows = triggerRepo.findByMarketAndTriggeredAtInDay(
                    m, MarketZones.startOfDay(m, day), MarketZones.startOfDay(m, day.plusDays(1)));
            for (StockAlertTrigger t : rows) batch.add(toPending(t));
        }
        if (batch.isEmpty()) return new ResendResult(ResendStatus.NO_EVENTS, 0, 0);

        // Task 125：以收件人為單位各寄一封（每位只含其訂閱警示的觸發）。
        Map<Long, RecipientBatch> byRecipient = groupByRecipient(batch);
        if (byRecipient.isEmpty()) return new ResendResult(ResendStatus.NO_RECIPIENTS, 0, 0);

        Map<String, Optional<byte[]>> chartCache = new LinkedHashMap<>();
        for (RecipientBatch rb : byRecipient.values()) {
            // Task 248：補發一律不夾帶日曆邀請——使用者主動全量重寄歷史觸發，再進日曆只會製造重複事件，
            // 且使用者人就在畫面前，不需要推播。
            DigestMail mail = buildDigest(rb.triggers(), chartCache, false);
            String subject = String.format("[資產管理] 股票警示補發 %d 筆", mail.stockCount());
            emailService.sendHtml(List.of(rb.target().email()), subject, mail.html(), mail.inlineImages());
        }
        // 回傳「補發涵蓋的去重股票檔數」＋「實際寄達的收件人數」（per-recipient 後兩者皆有意義，前端提示用）
        int distinctStocks = (int) batch.stream()
                .map(t -> t.stockCode + " " + t.market).distinct().count();
        return new ResendResult(ResendStatus.SENT, distinctStocks, byRecipient.size());
    }

    /**
     * trigger 列 → PendingTrigger：回查條件文案（孤兒觸發 fallback「警示觸發」，不靜默丟棄該筆）。
     *
     * <p>Task 253：{@code group_id} 非空的列是一次 AND 觸發（{@code alert_id} 必為 null，
     * 由 {@code ck_sat_alert_xor_group} 保證），文案改以群組成員經 {@code buildGroupLabel} 還原，
     * 與 live 寄出的合併 label 同一份邏輯。**必須先判 groupId** —— 直接沿用
     * {@code alertRepo.findById(t.getAlertId())} 會對 null 主鍵丟
     * {@code InvalidDataAccessApiUsageException}，整批補發連帶失敗。
     */
    private PendingTrigger toPending(StockAlertTrigger t) {
        String label = t.getGroupId() != null ? groupLabelFor(t.getGroupId()) : singleLabelFor(t.getAlertId());
        return new PendingTrigger(
                t.getAlertId(), t.getGroupId(),
                t.getStockCode(), t.getMarket(),
                resolveStockName(t.getStockCode(), t.getMarket()), label, t.getPurpose(),
                t.getTriggeredAt(), t.getPrice(),
                t.getMonthlyMa(), t.getQuarterlyMa(), t.getAnnualMa(),
                t.getKValue(), t.getDValue());
    }

    /** 獨立條件的補發文案；alert 已刪除（或 alert_id 為 null）則用孤兒 fallback。 */
    private String singleLabelFor(Long alertId) {
        if (alertId == null) return "警示觸發";
        return alertRepo.findById(alertId).map(StockAlertService::buildLabel).orElse("警示觸發");
    }

    /**
     * 複合條件的補發文案：以成員（依 displayOrder 升冪）重組合併 label，{@code ind} 傳 null
     * ——補發還原的是歷史觸發，不該附上「此刻」換算的觸發價（比照獨立條件走無指標的 buildLabel）。
     *
     * <p>群組已被刪除時成員會隨 {@code fk_stock_alert_group ... ON DELETE CASCADE} 一併消失，
     * {@code buildGroupLabel} 對空成員回空字串 → 這裡轉成孤兒 fallback「警示觸發」，該筆照樣寄出。
     */
    private String groupLabelFor(Long groupId) {
        String label = StockAlertService.buildGroupLabel(
                alertRepo.findByGroupIdOrderByDisplayOrderAsc(groupId), null);
        return label.isEmpty() ? "警示觸發" : label;
    }

    /**
     * 各市場「最後交易日」：交易日且已過開盤＝當日；盤前 / 週末 / 國定假日則回溯至最近交易日。
     * 交易日判定委派 {@link MarketDataService#isTradingDay}（與抓價 / 觸發共用同一假日表；
     * 開盤時刻 台 09:00 / 美 09:30 / 英 08:00）。
     */
    private LocalDate lastTradingDate(String market) {
        ZoneId zone = MarketZones.resolve(market);
        LocalTime open = MarketZones.openTime(market);
        ZonedDateTime nowZ = ZonedDateTime.now(zone);
        LocalDate day = nowZ.toLocalDate();
        if (nowZ.toLocalTime().isBefore(open)) day = day.minusDays(1); // 盤前 → 前一交易日
        while (!marketDataService.isTradingDay(market, day)) {          // 跳過週末與國定假日
            day = day.minusDays(1);
        }
        return day;
    }

    /**
     * 該市場此刻是否在「可寄送警示 email」時段：市場時區交易日，且 open ≤ now ≤ close + {@link #SEND_GRACE_MINUTES} 分。
     * 開收盤時刻取自 {@link MarketZones}（單一來源）；交易日（含國定假日判定）委派
     * {@link MarketDataService#isTradingDay}，與 computeTriggeredAt / lastTradingDate / 抓價排程共用同一假日表。
     */
    private boolean withinSendWindow(String market) {
        ZoneId zone = MarketZones.resolve(market);
        ZonedDateTime nowZ = ZonedDateTime.now(zone);
        if (!marketDataService.isTradingDay(market, nowZ.toLocalDate())) return false; // 週末 / 國定假日不寄
        LocalTime nowT = nowZ.toLocalTime();
        LocalTime open = MarketZones.openTime(market);
        LocalTime close = MarketZones.closeTime(market).plusMinutes(SEND_GRACE_MINUTES);
        return !nowT.isBefore(open) && !nowT.isAfter(close);
    }

    public enum ResendStatus { SENT, NO_EVENTS, NO_RECIPIENTS, EMAIL_DISABLED }

    /** @param count 去重後股票檔數；@param recipientCount 實際寄達的收件人數（per-recipient；Task 125） */
    public record ResendResult(ResendStatus status, int count, int recipientCount) {}

    private List<PendingTrigger> drain() {
        List<PendingTrigger> out = new ArrayList<>();
        PendingTrigger t;
        while ((t = queue.poll()) != null) out.add(t);
        return out;
    }

    /**
     * HTML digest 本文 + 內嵌走勢圖（cid → PNG bytes）+ 去重後股票檔數 + 日曆事件用的逐檔摘要。
     *
     * <p>{@code calendarLines} 與信件正文**同源**（同一次迴圈、同一份分組與 label 去重結果）：
     * 若在 dispatcher 另外重算一份，日後改動這裡的 label 串接或 latest 判準就會與日曆內容靜默分歧。
     */
    private record DigestMail(String html, Map<String, byte[]> inlineImages, int stockCount,
                              List<String> calendarLines) {}

    /**
     * 組單封 digest（給單一收件人）。{@code chartCache}（前綴命名空間 + stockKey → PNG）跨收件人共用，
     * 同一檔股票的年圖與當日分時圖各只 render 一次；empty 代表已試過但渲染失敗 / 無資料，不重試。
     *
     * @param withCalendarNotice 這封信是否夾帶日曆邀請；為 true 時信末多一行「如何停用」提示。
     *                           必須由此參數決定，不可事後對回傳的 html 做字串 replace ——
     *                           那會與本方法的 HTML 字面值硬耦合，改樣式即靜默失效。
     */
    private DigestMail buildDigest(List<PendingTrigger> batch, Map<String, Optional<byte[]>> chartCache,
                                   boolean withCalendarNotice) {
        LinkedHashMap<String, List<PendingTrigger>> grouped = groupByStock(batch);
        Map<String, byte[]> images = new LinkedHashMap<>();
        List<String> calendarLines = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("<div style=\"font-family:'Helvetica Neue',Arial,'PingFang TC','Microsoft JhengHei',sans-serif;")
          .append("color:#0f172a;font-size:14px;line-height:1.7\">");
        sb.append("<p>您訂閱的股票觀察清單於以下時點觸發警示條件：</p>");
        int i = 0;
        for (List<PendingTrigger> group : grouped.values()) {
            i++;
            // 同一股票多條件 → 合併成一筆：用途 → 去重條件的關係必須保留，不能把不同用途的
            // label 壓成一串；技術快照（時間/股價/MA/KD）仍取最近一筆觸發。
            PendingTrigger latest = group.get(0);
            List<PurposeCondition> purposeConditions = new ArrayList<>();
            for (PendingTrigger t : group) {
                if (t.triggeredAt != null
                        && (latest.triggeredAt == null || t.triggeredAt.isAfter(latest.triggeredAt))) {
                    latest = t;
                }
                purposeConditions.add(new PurposeCondition(t.purpose, t.conditionLabel));
            }
            LinkedHashMap<String, LinkedHashSet<String>> mappedConditions =
                    purposeConditionMap(purposeConditions);
            String formattedPurposeConditions = formatPurposeConditions(mappedConditions);
            // 日曆事件 DESCRIPTION 的逐檔摘要：與下方正文取用同一份用途／條件 mapping，順序亦相同。
            calendarLines.add(calendarLine(latest.stockName, latest.stockCode, latest.market,
                    mappedConditions, latest.price));
            sb.append("<div style=\"margin:0 0 22px;padding:12px 14px;border:1px solid #e2e8f0;border-radius:8px\">");
            sb.append("<div style=\"font-weight:700;font-size:15px;margin-bottom:6px\">")
              .append(i).append(". ").append(esc(latest.stockName))
              .append(" (").append(esc(latest.stockCode)).append(' ').append(esc(latest.market)).append(") — ")
              .append(esc(formattedPurposeConditions)).append("</div>");
            sb.append(row("觸發時間", latest.triggeredAt == null ? "-" : TS_FMT.format(MarketZones.toLocal(latest.market, latest.triggeredAt))));
            // 觸發股價＝觸發當下價（與圖內 legend 的「最新收盤」語意不同，故保留為文字）。
            // 月線 / 季線 / 年線 / KD 數值已全部入圖（PNG legend），文字不再重複列出。
            sb.append(row("觸發股價", formatNumber(latest.price)));
            // 內嵌走勢圖（失敗則略過圖、文字照寄）；每封信內嵌圖數設上限，超過僅文字避免信過大。
            // 每檔最多兩張：年圖（近一年 股價+MA+KD）＋當日分時圖（分時價格線+昨收基準線+漲跌色）。
            // 以 stockKey（各自前綴命名空間）快取 PNG，跨收件人 / 同封內同股不重複 render。
            if (images.size() < MAX_CHARTS) {
                String code = latest.stockCode;
                String market = latest.market;
                // 年圖
                Optional<byte[]> png = chartCache.computeIfAbsent(
                        "price " + code + " " + market, k -> chartRenderer.renderPriceMaPng(code, market));
                if (png.isPresent()) {
                    String cid = "chart" + i;
                    images.put(cid, png.get());
                    sb.append("<img src=\"cid:").append(cid).append("\" alt=\"走勢圖\" ")
                      .append("style=\"display:block;margin-top:10px;max-width:100%;width:900px;height:auto;")
                      .append("border:1px solid #eee;border-radius:6px\"/>");
                }
                // 當日分時圖（無當日 tick / 繪圖失敗則略過此圖，年圖與文字照寄）
                Optional<byte[]> intraday = chartCache.computeIfAbsent(
                        "intraday " + code + " " + market, k -> chartRenderer.renderIntradayPng(code, market));
                if (intraday.isPresent()) {
                    String cid = "intraday" + i;
                    images.put(cid, intraday.get());
                    sb.append("<img src=\"cid:").append(cid).append("\" alt=\"當日分時走勢圖\" ")
                      .append("style=\"display:block;margin-top:10px;max-width:100%;width:900px;height:auto;")
                      .append("border:1px solid #eee;border-radius:6px\"/>");
                }
            }
            sb.append("</div>");
        }
        if (grouped.size() > MAX_CHARTS) {
            log.info("digest 內嵌走勢圖達上限 {}，其餘 {} 檔僅文字", MAX_CHARTS, grouped.size() - MAX_CHARTS);
        }
        // 收件人未被徵詢就被加進日曆，且 ics 帶 RSVP=FALSE（Gmail 卡片上沒有可拒絕的選項），
        // 故夾帶時必須給一條明確的停止路徑（Task 248）。
        if (withCalendarNotice) {
            sb.append("<p style=\"color:#94a3b8;font-size:12px\">")
              .append("本信附有 Google 日曆邀請，如不需要請告知寄件人於「警示通知設定」關閉。</p>");
        }
        sb.append("<p style=\"color:#64748b\">— 資產管理系統</p></div>");
        return new DigestMail(sb.toString(), images, grouped.size(), calendarLines);
    }

    /** 單一用途／條件配對；供 digest 與純單元測試共用。 */
    static record PurposeCondition(String purpose, String conditionLabel) {}

    /**
     * 依首次出現順序建立「用途 → 去重條件」映射。未知／null 是舊資料防禦性 fallback，
     * 一律誠實顯示為 {@code UNSPECIFIED}，不能猜測成買進或賣出。
     */
    static LinkedHashMap<String, LinkedHashSet<String>> purposeConditionMap(
            Collection<PurposeCondition> conditions) {
        LinkedHashMap<String, LinkedHashSet<String>> result = new LinkedHashMap<>();
        if (conditions == null) return result;
        for (PurposeCondition condition : conditions) {
            if (condition == null) continue;
            result.computeIfAbsent(normalizePurpose(condition.purpose()), ignored -> new LinkedHashSet<>())
                    .add(condition.conditionLabel());
        }
        return result;
    }

    /** HTML 與日曆共用的用途文案，保留 map 的 insertion order 與每種用途內的條件順序。 */
    static String formatPurposeConditions(Map<String, ? extends Collection<String>> mappedConditions) {
        if (mappedConditions == null || mappedConditions.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, ? extends Collection<String>> entry : mappedConditions.entrySet()) {
            Collection<String> labels = entry.getValue();
            parts.add(purposeLabel(entry.getKey()) + "：" + (labels == null ? "" : String.join("、", labels)));
        }
        return String.join("；", parts);
    }

    private static String normalizePurpose(String purpose) {
        return StockAlertService.PURPOSE_BUY.equals(purpose) || StockAlertService.PURPOSE_SELL.equals(purpose)
                ? purpose : StockAlertService.PURPOSE_UNSPECIFIED;
    }

    private static String purposeLabel(String purpose) {
        return switch (normalizePurpose(purpose)) {
            case StockAlertService.PURPOSE_BUY -> "買進";
            case StockAlertService.PURPOSE_SELL -> "賣出";
            default -> "未設定";
        };
    }

    /**
     * 日曆事件 DESCRIPTION 的單檔摘要行（Task 248）。它和 HTML digest 共用
     * {@link #formatPurposeConditions(Map)}，避免兩者對同檔混合用途的條件歸屬分歧。
     */
    static String calendarLine(String stockName, String stockCode, String market,
                               Map<String, ? extends Collection<String>> mappedConditions, BigDecimal price) {
        return String.format("%s (%s %s) — %s 觸發價 %s",
                stockName, stockCode, market,
                formatPurposeConditions(mappedConditions),
                formatNumber(price));
    }

    private static String row(String label, String value) {
        return "<div><span style=\"color:#64748b\">" + label + "：</span>" + esc(value) + "</div>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** 同一股票（stockCode+market）的觸發合併成一組，保留首次出現順序（= digest 顯示順序）。 */
    private static LinkedHashMap<String, List<PendingTrigger>> groupByStock(List<PendingTrigger> batch) {
        LinkedHashMap<String, List<PendingTrigger>> grouped = new LinkedHashMap<>();
        for (PendingTrigger t : batch) {
            grouped.computeIfAbsent(t.stockCode + " " + t.market, k -> new ArrayList<>()).add(t);
        }
        return grouped;
    }

    private static String formatNumber(BigDecimal n) {
        if (n == null) return "-";
        return n.stripTrailingZeros().toPlainString();
    }

    /**
     * 委派 {@link StockMasterService#resolveNameLocalOnly}（Task 254 收斂）。行為與遷移前一字不差：
     * {@code 0000}＋台股 →「台股大盤」；否則查本地主檔；查無回代號本身；不打外部 API。
     *
     * <p>收斂的理由：警示觸發匯出的 JSON 也要顯示股名，那是同一個顯示欄位；兩份實作必然分歧。
     * <b>不可改用 {@code StockMasterService.resolveName}</b>——那一支查無主檔時會打外部行情 API
     * 並寫回主檔、排 10 年回補，查無最終回空字串。
     */
    private String resolveStockName(String code, String market) {
        return stockMasterService.resolveNameLocalOnly(code, market);
    }

    /**
     * 佇列中的單筆待寄觸發。
     *
     * <p>{@code alertId} 與 {@code groupId} **恰好一個非空**（Task 253）：前者是獨立單一條件、
     * 後者是複合條件群組的一次 AND 觸發；兩者決定去哪一張 join 表查收件人，
     * 也是 {@code stock_alert_trigger.ck_sat_alert_xor_group} 在記憶體中的對應不變式。
     */
    private record PendingTrigger(
            Long alertId,
            Long groupId,
            String stockCode,
            String market,
            String stockName,
            String conditionLabel,
            String purpose,
            Instant triggeredAt,
            BigDecimal price,
            BigDecimal monthlyMa,
            BigDecimal quarterlyMa,
            BigDecimal annualMa,
            BigDecimal kValue,
            BigDecimal dValue) {}
}
