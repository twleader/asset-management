package com.steven.assets.bff.commodityprice;

import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CommodityPriceView（公開資訊 → 油價金價）專屬 BFF（Requirement 40 / Task 202）。
 *
 * 三個標的（WTI／BRENT／GOLD）為全域公開行情，無 owner 過濾。
 * 外部來源失敗一律降級回空序列而非 5xx——頁面顯示「查無資料」比整頁錯誤好。
 */
@RestController
@RequestMapping("/api/bff/commodity-price")
@RequiredArgsConstructor
public class CommodityPriceBffController {

    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    private final WebClient businessServicesClient;

    private static final ParameterizedTypeReference<Map<String, List<Map<String, Object>>>> SERIES_MAP =
            new ParameterizedTypeReference<>() {};

    private static final ParameterizedTypeReference<Map<String, Object>> MAP =
            new ParameterizedTypeReference<>() {};

    /**
     * GET /api/bff/commodity-price
     * 開頁載入：先 trigger refresh 補最新收盤（失敗不擋主流程），再回傳近 10 年三序列與統計摘要。
     */
    @GetMapping
    public Mono<ResponseEntity<Map<String, Object>>> getHistory() {
        Mono<Void> refresh = businessServicesClient.post()
                .uri("/api/market-data/commodity/refresh")
                .retrieve()
                .bodyToMono(Void.class)
                .onErrorResume(e -> Mono.empty());

        String today = LocalDate.now().toString();
        String tenYearsAgo = LocalDate.now().minusYears(10).toString();

        return refresh.then(businessServicesClient.get()
                .uri(uri -> uri.path("/api/market-data/commodity")
                        .queryParam("start", tenYearsAgo)
                        .queryParam("end", today).build())
                .retrieve()
                .bodyToMono(SERIES_MAP)
                .onErrorReturn(Collections.emptyMap())
                .map(series -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("series", series);
                    body.put("summary", CommodityPriceSummary.of(series, LocalDate.now(TAIPEI)));
                    return ResponseEntity.ok(body);
                }));
    }

    /**
     * POST /api/bff/commodity-price/refresh — 手動「更新資料」按鈕。
     *
     * <p>依序（非平行）呼叫 business 的兩支端點並合併回應（337.13b）：先
     * {@code POST /api/market-data/commodity/refresh}（三標的增量回補 ＋ 十年清理），
     * 再 {@code POST /api/market-data/commodity/live-refresh}（跑一輪即時報價抓取），
     * 合併為 {@code {backfilled: …, live: …}}。開頁的 {@code GET /api/bff/commodity-price}
     * 維持現狀、不追加即時刷新（理由見 337.12：避免每次開頁多打 3 個 Yahoo curl 子程序）。
     */
    @PostMapping("/refresh")
    public Mono<ResponseEntity<Map<String, Object>>> refresh() {
        return businessServicesClient.post()
                .uri("/api/market-data/commodity/refresh")
                .retrieve()
                .bodyToMono(MAP)
                .flatMap(backfillResp -> businessServicesClient.post()
                        .uri("/api/market-data/commodity/live-refresh")
                        .retrieve()
                        .bodyToMono(MAP)
                        .map(liveResp -> {
                            Map<String, Object> merged = new HashMap<>();
                            merged.put("backfilled", backfillResp.get("backfilled"));
                            merged.put("live", liveResp);
                            return ResponseEntity.ok(merged);
                        }));
    }

    /**
     * GET /api/bff/commodity-price/live — 三標的盤中即時報價 passthrough（337.13）。
     * 不直查 DB 或直連外部行情；business 端失敗時降級回空 quotes 而非 5xx
     * （頁面顯示既有 DB 收盤比整頁錯誤好，比照本控制器既有慣例）。
     */
    @GetMapping("/live")
    public Mono<ResponseEntity<Map<String, Object>>> getLive() {
        return businessServicesClient.get()
                .uri("/api/market-data/commodity/live")
                .retrieve()
                .bodyToMono(MAP)
                .onErrorReturn(Map.of("marketOpen", false, "quotes", Map.of()))
                .map(ResponseEntity::ok);
    }

    // ===== 排程自動匯出設定（Requirement 41 / Task 203，per-user owner-scoped）=====
    // 沿用 businessServicesClient（WebClientConfig.tenantHeaderFilter 自動帶 X-User-* → 後端 ownerFilter 縮到本人）。

    @GetMapping("/export/schedules")
    public Mono<ResponseEntity<Map<String, Object>>> getExportSchedules() {
        return businessServicesClient.get().uri("/api/commodity-export/schedules")
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
    @PostMapping("/export/schedules")
    public Mono<ResponseEntity<Map<String, Object>>> createExportSchedule(@RequestBody Map<String, Object> body) {
        return businessServicesClient.post().uri("/api/commodity-export/schedules").bodyValue(body)
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
    @PutMapping("/export/schedules/{id}")
    public Mono<ResponseEntity<Map<String, Object>>> updateExportSchedule(@org.springframework.web.bind.annotation.PathVariable Long id, @RequestBody Map<String, Object> body) {
        return businessServicesClient.put().uri("/api/commodity-export/schedules/{id}", id).bodyValue(body)
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
    @org.springframework.web.bind.annotation.DeleteMapping("/export/schedules/{id}")
    public Mono<ResponseEntity<Map<String, Object>>> deleteExportSchedule(@org.springframework.web.bind.annotation.PathVariable Long id) {
        return businessServicesClient.delete().uri("/api/commodity-export/schedules/{id}", id)
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
    @PostMapping("/export/schedules/{id}/run-now")
    public Mono<ResponseEntity<Map<String, Object>>> runExportNow(@org.springframework.web.bind.annotation.PathVariable Long id) {
        return businessServicesClient.post().uri("/api/commodity-export/schedules/{id}/run-now", id)
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
    @RequestMapping(value = "/export/schedule", method = {org.springframework.web.bind.annotation.RequestMethod.GET, org.springframework.web.bind.annotation.RequestMethod.PUT})
    public void retiredExportSchedule() { throw retiredExport(); }
    @PostMapping("/export/run-now")
    public void retiredRunExportNow() { throw retiredExport(); }
    private org.springframework.web.server.ResponseStatusException retiredExport() {
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.GONE,
                "匯出設定已改為多筆獨立排程，請重新整理頁面");
    }

    /** 目錄列舉沿用 Requirement 34 既有的 business 端點（語意相同＝列出基底下子目錄），不新增第四份實作。 */
    @GetMapping("/export/browse")
    public Mono<ResponseEntity<Map<String, Object>>> browseExportDir(
            @RequestParam(value = "subpath", required = false, defaultValue = "") String subpath) {
        return businessServicesClient.get()
                .uri("/api/export-schedule/browse?subpath={subpath}", subpath)
                .retrieve()
                .bodyToMono(MAP)
                .map(ResponseEntity::ok);
    }

    /**
     * GET /api/bff/commodity-price/export?start=&end= — passthrough 下載 .xlsx。
     * 連同 business 回的 Content-Disposition 一併轉出，前端才能取到預設檔名。
     */
    @GetMapping("/export")
    public Mono<ResponseEntity<byte[]>> export(
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {
        return businessServicesClient.get()
                .uri(uri -> {
                    var u = uri.path("/api/market-data/commodity/export");
                    if (start != null && !start.isBlank()) u.queryParam("start", start);
                    if (end != null && !end.isBlank()) u.queryParam("end", end);
                    return u.build();
                })
                .accept(MediaType.APPLICATION_OCTET_STREAM)
                .retrieve()
                .toEntity(byte[].class)
                .map(e -> {
                    ResponseEntity.BodyBuilder b = ResponseEntity.ok();
                    e.getHeaders().forEach((k, v) -> v.forEach(val -> b.header(k, val)));
                    return b.body(e.getBody());
                });
    }

    /**
     * Google Drive 資料夾樹懶載入（Requirement 51 / Task 243）：passthrough 至 business
     * {@code /api/export-schedule/browse-gdrive}。
     *
     * <p><b>八個匯出頁全部指向同一支 business 端點</b>——Drive 目錄列舉全庫只有一份實作
     * （CLAUDE.md「同義欄位、同一 business service API」）；BFF 各建一支則是「一頁一 BFF」的要求，
     * 兩者不衝突。
     *
     * <p><b>刻意不做 onErrorReturn 降級</b>：remote 未設定／授權失效時 business 回 503 帶可讀訊息，
     * 必須讓它浮到前端 dialog 顯示。降級成空清單會讓使用者誤讀為「Drive 裡沒有資料夾」而以為選錯位置。
     */
    @GetMapping("/export/browse-gdrive")
    public Mono<ResponseEntity<Map<String, Object>>> browseGdriveExportDir(
            @RequestParam(value = "subpath", required = false, defaultValue = "") String subpath) {
        return businessServicesClient.get()
                .uri("/api/export-schedule/browse-gdrive?subpath={subpath}", subpath)
                .retrieve().bodyToMono(MAP).map(ResponseEntity::ok);
    }
}
