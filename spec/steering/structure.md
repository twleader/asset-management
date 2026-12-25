# Structure Steering — 資產管理系統

> **用途：** 本文件由 AWS KIRO SDD 在每次對話中載入，提供「程式碼放在哪、命名規則、模組界線」的長期 context。本文件描述穩定的目錄結構與慣例；新增檔案時請依此放置。

> **Task513 現況修訂：** backend 已落地的固定 HTTP／Redis 窄介面位於 `service/port/`，行情六能力的實際名稱是 `MarketDataReadPort`，取代下文 Task404 的規劃名稱 `InternalMarketDataPort`；其他 ports 為 HistoricalData／MacroData／ReadOnlyIntraday／DividendSync／PriceRefresh／CrawlerRun／FundMaintenance／TechnicalHistoryBackfill，以及 PriceCacheRead／CooldownStore。實作位於 integration 或既有 outer client，neutral records／ETF parser 位於 `model/marketdata`。external-materials 的 14 個 ports 位於 `service/port`，共享 values／純 helper／codec 位於 `model/marketdata`；Python 的 consumer Protocol／captures／errors／純 helpers／config values 已中立化。此段只更新本輪架構落地位置，不代表 Tasks401–404 其餘功能／生命週期需求已完成。

---

## 1. Repository Top-Level

```
asset-management/
├── pom.xml                        # Maven 聚合專案，不是各服務的 parent
├── common/                        # backend 與 external-materials-service 共用的純 Java 計算（無 Spring、無 IO）；變更時須提高版本號
├── backend/                       # business-services（領域邏輯 + JPA）
├── bff/                           # BFF（Spring Cloud Gateway + 聚合 controller）
├── external-materials-service/    # 抓價 / NAV / 配息子系統
├── fubon-broker-service/          # 富邦 proprietary SDK 的 Python/Linux 唯讀 adapter
├── api-gateway/                   # Docker 外部唯讀 API 的 Nginx exact allowlist
├── frontend/                      # Vue 3 SPA
├── db/
│   ├── init/                      # 容器初始化 SQL（01_dump.sql 含真實資料，gitignored）
│   └── schema.sql                 # DB schema 的唯一標準（schema-only pg_dump）。表存在與否、
│                                  #   欄位／型別／位數／nullable／預設值／CHECK／索引一律以本檔
│                                  #   為準；與運行中 DB 的同步由 scripts/spec-check.sh 的 B10
│                                  #   機械查核——B10 呼叫 scripts/tests/schema-sql-drift-test.sh
│                                  #   逐位元全文比對。發現本檔與運行中 DB 不一致，就是本檔過期，
│                                  #   依本檔檔頭「重新產生」段的指令重產並納入本次變更。另注意
│                                  #   B10 是 lagging 檢查、跑在實作「之前」，剛動過 db/changelog/**
│                                  #   的當下本檔可能尚未重產，此時在本檔查不到某張表，代表本檔
│                                  #   過期需要重產
├── data/                          # H2 本機開發 DB（gitignored）
├── scripts/                       # 維運腳本 + git hooks
│   ├── db-export.sh
│   ├── db-import.sh
│   ├── git-hooks/
│   │   └── commit-msg             # 強制 SDD 同步（只驗 spec/ 有無變更）
│   └── spec-check.sh              # spec 變更的機械前置檢查
├── spec/                          # ⭐ SDD 規格文件（單一真實來源）
│   ├── requirements.md            # User Stories + AC
│   ├── design.md                  # 架構 / ERD / API
│   ├── tasks.md                   # 任務索引 ＋ 尚未歸檔區段
│   ├── tasks/                     # 任務檔（archive/ 歷史、tNNN_*.md 新制）
│   └── steering/                  # ⭐ 長期 context（本檔所在處）
│       ├── product.md
│       ├── tech.md
│       └── structure.md
├── .claude/                       # skills（run-stack / commit-merge-push / spec-review）、worktrees
├── docker-compose.yml
├── start.sh
├── .env.example                   # （.env 本身 gitignored）
├── AGENTS.md
├── INSTALLATION.md                # 搬機安裝手冊
└── CLAUDE.md                      # 開發規範摘要（指向本 steering）
```

---

## 2. Backend（business-services）`backend/`

### 2.1 目錄結構

```
backend/
├── pom.xml
├── Dockerfile
├── data/                                      # 開發用 H2
└── src/main/
    ├── java/com/steven/assets/
    │   ├── AssetManagementApplication.java    # @SpringBootApplication entry
    │   ├── config/
    │   │   ├── DataInitializer.java           # Seed Data（依賴清單 / fund_master / ...）
    │   │   ├── RedisSubscriberConfig.java     # Redis Pub/Sub 訂閱
    │   │   └── WebConfig.java
    │   ├── controller/                        # REST endpoints（/api/{resource}）
    │   ├── service/                           # 領域邏輯
    │   │   ├── marketdata/                    # InternalMarketDataPort；只宣告既有六種 internal 能力
    │   │   ├── fubon/                         # secretless readiness／calendar／name／write／lock ports；owner policy
    │   │   └── export/                        # 匯出中介模型 ExportDoc ＋ 兩個 renderer ＋ 雙檔落地（Req 55）
    │   ├── integration/marketdata/            # 外層 internal WebClient adapter（不連 vendor）
    │   ├── integration/fubon/                 # 原broker HTTP／config；owner-directory與report持久化adapter
    │   ├── repository/                        # Spring Data JPA repo
    │   ├── model/                             # JPA Entity + Embedded ID；中立值與 entity 分離
    │   │   ├── marketdata/                    # MarketDataResults／ETF 純分類；不依 HTTP／concrete service
    │   │   └── fubon/                         # 保留既有 Fubon 領域 entity；Task406 延後，不建立 report entity
    │   └── dto/                               # Java records（request/response）
    └── resources/
        ├── application.yml
        └── db/                                # Liquibase changelogs
```

### 2.2 分層職責（嚴格遵守）

| 層 | 職責 | 不該做 |
|----|------|--------|
| **Controller** | HTTP 接收 / 格式驗證 / 委派 service / 統一回應碼 | 不寫業務邏輯、不直接讀 repository |
| **Service** | 領域邏輯、外部 API（透過 client）、事務邊界 | 不直接組 HTTP response |
| **Repository** | Spring Data JPA 查詢 | 不寫業務邏輯 |
| **Model（Entity）** | 資料表映射、JPA 註解、`@Enumerated(EnumType.STRING)` | 不寫業務邏輯（可放 helper getter） |
| **DTO** | Java `record`（不可變），request/response transport | 不放 JPA 註解、不持有 entity 參照 |

### Tasks404：富邦與 internal market-data 的 IO 邊界

MarketDataService 的規則、cache、ETF 台股純 DB 讀取保留在 service；六個既有 internal HTTP operation 由 InternalMarketDataPort 隔離，ExternalMaterialsMarketDataClient 負責 WebClient/base URL/codec/deadline。這不是通用代理：quote-detail 2秒、其餘讀取20秒、既有 closure-detect POST20秒，禁止請求端供任意URL。五個市場結果 record 移到中立 MarketDataResults，HTTP shape不變；不可讓port回傳concrete service/client內的nested DTO。

Fubon core只依secretless readiness、單一known-calendar與真正使用的local-name/upsert ports；FubonConfigState仍在外層lazy讀檔，含token Snapshot只給HTTPclient/filter，不進core。calendar委派既有MarketDataService維持同義值權威；StockMaster原proxy維持transaction/afterCommit歷史回補。純ETF分類與snapshot aggregate不為形式新增interface。固定帳務owner與fresh directory由獨立owner工作單元統一，不複製第二套選人規則。

ETF snapshot的單方法write port由原REQUIRES_NEW writer實作，回傳前已commit；庫存／銀行的單方法snapshot-lock port由原MANDATORY row-lock adapter實作，第一個DB operation與其他CRUD鎖序不變。所有新port回中立值或原真正domain entity，不回HTTPclient/private nested DTO；不替純業務流程或counter增空介面。

### Task405：Task394／395 私人同步的 owner 與寫入邊界

FubonSyncOwnerPolicy 只依小型 config/directory ports，固定專用設定的既存 ACTIVE ADMIN 且與 configured admin 相同才可寫；禁止 hardcode 私人 email、fallback 選人或建立 user。settlement writer 依 target snapshot→fresh owner，realized-gain writer 依 owner→realized table lock；均使用 fresh projection，不能從 OSIV 舊 AppUser 取得授權。只有部署 FUBON_SYNC_OWNER_EMAIL 可以精確新增，原 flags／秘密不改。行情／ETF／股利不套此個人 policy。

Task394 寫既有 latest snapshot 的唯一 transit target，資料相同零 mutation；Task395 寫既有 `realized_gain`，以 sync source/fingerprint/occurrence 與 partial unique index 保留重複數量並防止重跑。兩者都不寫 raw JSON、token、account 或 email，不呼叫 vendor 作名稱補全。Task406 的私人來源報表、其三張表與 GET/UI 都已延後；不能以來源報表取代或撤回 Task394／395 的本機投影。

### 2.3 命名慣例

| 類型 | 慣例 | 範例 |
|------|------|------|
| Entity | 領域名詞（單數） | `AssetSnapshot`、`StockHolding`、`FundMaster` |
| Repository | `{Entity}Repository` | `AssetSnapshotRepository` |
| Service | `{Domain}Service` | `AssetService`、`PriceQueryService` |
| Controller | `{Resource}Controller` | `AssetSnapshotController` |
| DTO | `{Entity}Dto.{Request|Response}`（巢狀 record） | `AssetSnapshotDto.FundResponse` |
| Config | `{Purpose}Config` 或 `{Purpose}Initializer` | `DataInitializer` |
| 設定主檔 Entity | `{Type}Entity` 或 `{Type}`（避免與業務 enum 衝突） | `DepositTypeEntity`、`MarketType`、`BrokerEntity` |

### 2.4 主要 Entity → Repository → Service 對應（節錄）

| Entity | Repository | Owning Service |
|--------|-----------|----------------|
| `AssetSnapshot` | `AssetSnapshotRepository` | `AssetService` |
| `BankDeposit` / `StockHolding` / `FundHolding` | 各自 Repository | `AssetService`（透過 cascade） |
| `Stock`（主檔） | `StockRepository` | `AssetService` / `WatchStockService` |
| `StockPriceHistory` | `StockPriceHistoryRepository` | `PriceQueryService` / `HistoricalDataService` |
| `StockAlert` / `StockAlertTrigger` | 對應 Repository | `StockAlertService` |
| `FundMaster` / `FundNav` / `FundDividendHistory` | 對應 Repository | `FundNavService` / `FundDividendService` |
| `Bank` / `BrokerEntity` / `DepositTypeEntity` / `MarketType` / `TransitFundType` | 對應 Repository | `InstitutionService` |
| `BackupRecord` / `BackupSetting` | 對應 Repository | `BackupService` |
| `TwseIndexDailyHistory` / `TaiwanGdpPerCapitaHistory` / `KoreaGdpPerCapitaHistory` | 對應 Repository | `MacroHistoryService` |

> `TwseIndexYearEndHistory` entity / repository 已於 **Task 97 移除**（`twse_index_year_end_history` 資料表保留不刪）。

### 2.5 API 命名規則

| 模式 | 範例 |
|------|------|
| 資源 CRUD | `GET/POST/PUT/DELETE /api/{resource}` |
| 軟停用切換 | `PATCH /api/{resource}/{id}/active` |
| 設定管理 | `/api/settings/{resource}`（少數仍用 `/api/{resource}`） |
| 市場資料 | `/api/market-data/{action}` |
| SSE | `/api/market-data/prices/stream`（text/event-stream） |
| 異常 | 統一由 `GlobalExceptionHandler` 處理 |

---

## 3. BFF `bff/`

### 3.1 目錄結構（一頁面一資料夾）

```
bff/src/main/java/com/steven/assets/bff/
├── config/                       # WebClient、Gateway route
├── common/                       # 跨頁共用工具（如 SnapshotEnricher）
├── dashboard/                    # → DashboardView
│   └── dto/
├── snapshotform/                 # → SnapshotFormView
├── snapshotdetail/               # → SnapshotDetailView
├── snapshotlist/                 # → SnapshotListView
├── assethistory/                 # → AssetHistoryView
├── realizedgain/                 # → RealizedGainView
├── exchangerate/                 # → ExchangeRateView
├── tradingcalendar/              # → TradingCalendarView
├── stockalert/                   # → StockAlertView
├── watchstock/                   # → WatchStockView
├── stockanalysis/                # → StockAnalysisDialog（跨 view 共用元件）
├── gdptwse/                      # → GdpTwseView
├── fund/                         # → FundSettingsView
├── marketdata/                   # /api/bff/market-data/* passthrough + SSE
├── fubonapi/                     # FubonApiInfoBffController 的 APIS 靜態目錄；Task403 service/篩選重構尚未實作
├── settings/                     # 共用 settings utility
├── banksettings/                 # → BankSettingsView（純 passthrough）
├── brokersettings/               # → BrokerSettingsView
├── deposittypesettings/          # → DepositTypeSettingsView
├── markettypesettings/           # → MarketTypeSettingsView
├── transitfundtypesettings/      # → TransitFundTypeSettingsView
├── backuprestore/                # → BackupRestoreView
└── backup/                       # 備份相關共用
```

富邦 API 目錄沿既有 authenticated `GET /api/bff/fubon-api`，現有 `FubonApiInfoBffController` 只回 private static `APIS` 的 52 列原順序；Task403 的 service／後端 `connected/category/keyword` 篩選尚未實作。現有 Vue 暫行以本地 computed filter 篩選並取消過期請求。httpEndpoint 有值即可顯示，安全預檢與完整串接不同；沒有 broker 試打按鈕。BFF 完整 book 必與 raw quote 同 stockCode/market；唯一 FubonBridgeQuote typed tradingDate 為 LocalDate，raw19欄仍維持原 ISO String/JSON。

Task406 的私人來源報表頁已延後；現有 BFF 不建立該 route、client、DTO 或導航，也不以它影響 Fubon API 靜態目錄。Task425 接入當日分價量與歷史日 K 後，目錄為52/23/29。

### 3.2 BFF 設計鐵則

1. **一個前端頁面 → 一個資料夾 + 一支 Controller（或 Gateway route）。** 即使純 passthrough 也要建立。
2. **前端頁面 BFF 路徑前綴：** `/api/bff/{page-name}/...`。Gateway route 將 `/api/bff/{page}/**` rewrite 為 `/api/{resource}/**`。
   - **Task 482 current-state amendment（優先於下方舊的十九條／唯一 POST 敘述）：**9090 manifest 是 23 個 exact method/path pairs（19 GET、4 POST）。`POST /api/srpp/daily-report-mail` 與 `GET /api/srpp/daily-report-mail/{idempotencyKey}` 不在 `/api/public/**`、採 service Bearer token；另有 `POST /api/public/srpp/event-evidence/capture`、`POST /api/public/srpp/daily-decision/evaluate`。四個 POST 均須同時存在 gateway、BFF、frontend exact deny、Tailscale、OpenAPI 及 parity tests；只建立 SMTP 稽核、事件證據或 report-only decision result，絕不授權券商交易。
   - **Task 481 事件證據契約（不新增路徑，manifest 仍 23 pairs）：**`POST /api/public/srpp/event-evidence/capture` 的 BFF `event()` 先 415／空 body 400，再由 `SrppEventEvidenceCapture` 嚴格解析（重複 member、非 object、`ownerEmail` 格式錯 → 400 且零 outbound）、`SrppOwnerResolver` 解析 owner（失敗 503 `OWNER_UNAVAILABLE`）、帶 owner headers 轉送原始 bytes（10 秒逾時）並驗證 business 回應（不符 502 `UPSTREAM_INVALID`）；business `EventEvidenceCaptureService` 驗證引用、以 `RiskEvidenceEvaluator`／`SrppRiskRubricV1` 計分並寫入不可變 `srpp_event_evidence_bundle`。request／response／422 schema 見 `docs/openapi/docker-external-api.yaml`（1.22.0）的 `SrppEventEvidenceCaptureRequest`、`SrppEventEvidenceBundleResponse`、`SrppEvidenceRejectedProblem`；回應恆為 `tradeAuthorization:false`、`placesOrders:false`。
   - **具名、限縮例外（Requirements 67／68／70／71／78／79／86／108–113／118／163／165／171／174／175；Tasks 317／325／327／329／337／338／347／372／373／375–378／383／452–454／456／467／472／473）**：BFF 只對十九條 manifest 的 exact path/method 開放：十八條 GET `GET /api/quotes`、`GET /api/quotes/one`、`GET /api/public/market-index`、`GET /api/assets/latest`、`GET /api/public/exchange-rate/usd-twd`、`GET /api/public/market-analysis/today`、`GET /api/public/portfolio-advice/latest`、`GET /api/public/trading-radar/today`、`GET /api/public/trading-radar/stock`、`GET /api/public/transactions`、`GET /api/public/trading-calendar`、`GET /api/public/commodity-prices`、`GET /api/public/srpp/daily-context`、`GET /api/public/srpp/calculation-context`、`GET /api/public/srpp/calculations`、`GET /api/public/srpp/market-facts`、`GET /api/public/srpp/completed-technicals`、`GET /api/public/srpp/technical-series`，以及唯一 POST `/api/public/crawler-data/rescan`。`portfolio-advice/latest`、`assets/latest`、兩支交易雷達及交易紀錄是 owner-scoped：不帶 `email` 時走 configured-admin bootstrap、顯式 tenant header 和 cleared caller identity；Requirement 140 起這五支可另帶 `email` query 參數改依該帳號查詢（只驗 `isActive()`，不要求為 configured-admin），細節見 `spec/requirements.md`／`spec/design.md` Requirement 140；`GET /api/public/srpp/daily-context`（Requirement 163）沿用同一 selector，但空白 email 回 400，且兩種 lookup 都有 5 秒逾時；雷達 `today` 是第一頁 typed list，`stock` 只回當次 current-read exact `(stockCode,market)` full detail，交易紀錄只讀保存的 ledger。交易日曆、commodity-prices 與 completed-technicals 是 global no-tenant market-data read：commodity batch 只經 qualified no-tenant business client 一次讀既有已持久化 WTI／BRENT／GOLD live 聚合，固定 slots 且無 refresh、vendor I/O 或寫入。Quotes 由 BFF no-tenant container clients 讀 external-materials 原始 19 欄，再從明列 business readonly market endpoints 加入公開市場 `marketData`（Requirement 165：`/one` 在 raw 204 時，19 欄改由同一 no-tenant business client 的唯讀 `/api/market-data/history/stock` 組成 30 日內最近收盤的 `CLOSE_FALLBACK`，不寫任何快取、不呼叫 Fubon bridge），並可由同一 immutable result 追加 `quoteDetail`、`bidLevels`、`askLevels`、`dividendHistory`；不得讀或回傳個人持股／成本／交易／快照。禁止任何 wildcard／descendant、同路徑其他 method與前端 view 援引；Controller 仍只委派 service，BFF 不直查 DB 或外部行情。每個 9090 exact path/method 都必須在 `docs/openapi/docker-external-api.yaml` 有同 commit 的完整 OpenAPI 3 operation，gateway 與文件 path/method 集合必須機械相等；YAML 每次變更都必須重產本專案 Swagger Markdown 並覆寫 `/Users/steven/Project/SRPP/docs/9090 Port API Swagger.md`，且對 API、input、output 和所有 class attribute 提供具體說明。USD/TWD 的每 2 秒外部抓取與 live Redis producer只屬於 `external-materials-service`，business/BFF 僅唯讀 cache/DB 與聚合。
   - **具名、限縮的行情五檔資料來源例外（Requirement 87／Task 348；Requirement 108／Task 372；Requirement 109／Task 373；Requirement 110／Task 375；Requirement 114／Task 379）**：登入後共用 `StockAnalysisDialog`、`/api/quotes*` 的 `marketData.quoteDetail` 與同一 response 的 direct `quoteDetail`／`bidLevels`／`askLevels` 都只讀同一個 typed persisted snapshot。它只由 `TwLiveQuoteDispatcher` 已授權十秒台股 round 建立：完整 Fubon snapshot 是 primary `FUBON_BOOKS`，只有該輪 selected code 缺完整 Fubon book 才可由 bounded 8-code fair-cursor Yahoo worker 寫完整 `YAHOO_TW` fallback。PostgreSQL 以 atomic comparator/revision 寫 canonical row，Redis 只接受 strict-newer DB revision；query path 將 Redis 當 candidate，必以 PostgreSQL current revision 驗證後才回 cache，否則回完整 DB canonical，仍是 pure read。禁止 request-time Yahoo／富邦／dispatcher／writer 外呼，也不得寫 generic quote、index、tick、day-H/L 或 SSE。它不是權威即時價，不能供估值、損益、下單、警示或 SSE 使用；direct batch projection 只提供同一份市場五檔供累計深度判讀，無個人資產資料。business 只能 proxy／fail-soft；該頁籤與 direct batch projection 以外的即時價仍只走 Redis、收盤價仍只走 `stock_price_history`。
   - **Requirement 114／Task 379 current-state rule for order books:** The FUBON-only source statement above is superseded for the existing ten-second producer and for the source eligibility of the same immutable direct quote projections. A selected Taiwan code without a valid complete Fubon book in that exact batch may go to a separate bounded Yahoo worker, whose only successful source is `YAHOO_TW`; valid Fubon books remain primary `FUBON_BOOKS`. Both must be complete, single-source five-level snapshots and only those two sources may appear on an available nested/direct response. PostgreSQL atomically applies the only source-aware comparator (same source strictly newer; Fubon may replace Yahoo; Yahoo may replace Fubon only with a strictly newer source time) and assigns a strictly increasing canonical revision. Redis accepts only a strict-newer DB revision, while reader validates that revision with PostgreSQL before serving cache. Yahoo uses an 8-code fair cursor plus typed outcomes: only HTTP 404 may advance a serial `.TW` probe to `.TWO`; a valid matching 2xx snapshot is FOUND regardless of `TAI`/`TWO`, while any other failure is not a suffix fallback. This does not create request-time vendor I/O: `/api/quotes*`, BFF, business and quote-detail reader only perform Redis/DB pure reads, and unavailable/unsupported results keep `source=null`. It never authorizes generic price writes, orders, valuation, alerts, SSE, or personal data.
   - **Requirement 115／Task 380 Taiwan LIVE radar projection:** `TwLiveQuoteDispatcher` may pass only the current input ∩ current per-owner Taiwan radar (latest holding snapshot ∪ Taiwan alert, excluding `0000`) to **any** Taiwan live market-data provider: Fubon `purpose=LIVE`, MIS, Yahoo and book workers. Radar-empty/read-error causes zero Taiwan live external request, not the old generic MIS→Yahoo path. A validated full normalized Fubon per-code response is DB-canonical then mirrored in its dedicated Redis key, preserving batch/status/reason/quote, complete adapter-wide counters and optional incomplete book data without becoming generic quote/tick/SSE data or containing owner/account/SDK secret payload. The existing 9090 `GET /api/quotes/one` may use one container-internal Redis/DB pure-read bridge to populate existing `DetailedLatestQuote` quote fields once from stored Fubon SUCCESS data only when source/trading-date/normalized timestamp match the raw canonical quote; otherwise raw remains authority and `premiumDiscountPct` remains independent raw NAV data. It appends only distinct Fubon metadata/failure/raw-returned-book fields; adapter-wide counters are never bridge/9090/no-tenant output. It must not create a synonymous nested quote or repeat price/OHLC/source/status fields. It never vendor-calls, cache-repairs, reads personal data or changes `GET /api/quotes` list shape.
   - **Requirement 116／Task 381 Fubon TAIEX stream:** Fubon `indices` WebSocket remains inside the Python adapter, which serves only the exact token-protected internal response stream `GET /internal/market-data/taiex-index/stream`; external-materials actively opens that GET and is the sole PostgreSQL／Redis writer. This is a read-only SSE response to an existing consumer request, never an adapter POST/reverse call. It is active only with `FUBON_ENABLED=true`, the dedicated stream flag, a valid deployment-resolved `intraday/tickers?type=INDEX&exchange=TWSE` symbol, and ready shared-token config; otherwise neither SDK nor Java GET/retry starts. Adapter holds one read-only subscription and only normalizes `{symbol,exchange,type,index,time}` to precision≤20/scale≤10 canonical decimal string; it never exposes raw SDK data or writes DB/Redis. Consumer uses source epoch microseconds as the only freshness authority, commits `fubon_taiex_index_latest` in an independent DB transaction before strict-newer `price:台股:0000`, never appends index ticks/day-HL or overwrites completed daily history. Raw stale/equal input cannot mutate cache; only an equal-time reread committed canonical DB row may repair missing/older Redis through the same Lua fence. Existing Yahoo two-minute index poll is fallback-only: a current Fubon DB row repairs Redis with no Yahoo request; absent Fubon state keeps current Yahoo behavior. No 9090/BFF/gateway/public route is added.
3. **跨頁共用邏輯放 `bff/common/`。** 如 `SnapshotEnricher`（注入歷史收盤價、合併 broker rows）。
4. **同義欄位 → 同一支 business service API。** BFF 不在不同頁重複呼叫不同 endpoint 取同義值。
   - **具名例外第一組（Task 285／286）：台股大盤的均線（MA5/20/60/240）目前有三份實作**——
     (1) 「股市大盤查詢」頁圖表走 `MarketIndexChartService.movingAverage`（BFF，BigDecimal，只用已落地日線收盤）；
     (2) 該頁匯出走 `ExcelExportService.indexMaAt`（backend，BigDecimal，同樣只用已落地日線收盤，
     Task 285 建立 MA5、Task 286 擴為四個視窗）；(3) 交易雷達／走勢圖／觀察清單走
     `TechnicalIndicatorService`（double，**盤中併入 Redis 即時點位**）。(1)(2) 定義相同（皆不含 live），
     彼此以「同定義同精度」保證同值，只是分屬 BFF／backend 兩處各自實作；(3) 因語意不同（含 live）另計。
     **擋住把 (1)(2) 收斂進 (3) 的是語意不是技術**：`TechnicalIndicatorService` 只覆蓋 `0000`＋`台股`
     （本頁另 9 個 code-keyed 指數：TPEX＋8 個海外指數，皆無分支），且會併 live——本頁圖表的另外三條線與匯出檔一律不含 live，
     換過去會讓同一張圖上出現兩種口徑。兩路徑對 `numeric(12,2)` 的台股收盤**算術上逐位相同**
     （和除以 5 恆為第三位小數為偶數的三位小數，碰不到 HALF_UP 邊界；50 萬組樣本實測 0 次不一致），
     故實際差異只出現在盤中、且來自 live 併入。**收斂的正解**是先決定「MA 要不要併 live」
     再統一 `TechnicalIndicatorService` 的算術路徑，屬獨立任務。
     詳見 `spec/design.md` 的 Requirement 45「週線MA5：唯一的計算欄」。
   - **具名例外之二（Task 335 登記，Task 336 收斂，狀態：已收斂）：IXIC（那斯達克綜合指數）的
     均線 MA5/20/60/240 有三份顯示用實作。** (a)「股市大盤查詢」頁圖表走 `MarketIndexChartService
     .movingAverage`（BFF）；(b) 交易雷達美股大盤分頁走
     `TechnicalIndicatorService.computeAllForNasdaq()` → `nasdaqSimpleMa`（backend）；(c) 該頁匯出的
     四條均線欄走 `ExcelExportService.indexMaAt`（backend——`findIndexDaily` 只有 `TWSE` 一條分支，
     其餘一律走 `us_index_daily_history`，`MacroHistoryService.DAILY_INDEX_CODES` 含 IXIC，
     **它確實會產出 IXIC 均線，不要誤記成只有台股**）。三者同讀 `us_index_daily_history` 的
     `index_code='IXIC'` 已落地日線收盤、都不併即時價。
     **免罪理由與 (1)(2) 同類——同定義同精度、分屬三處各自實作；但每一對的理由必須各自成立。**
     (a) 對 {(b),(c)} 是**建置結構**：`bff` 是獨立 Maven artifact `asset-management-bff`、`pom.xml`
     不依賴 backend，全 repo 三個 `pom.xml` 無 aggregator、無共用程式模組，跨不過去。
     **(b) 對 (c) 不適用建置結構這個理由**——兩者同在 `backend` 這一個 module、同一個 Spring
     context，寫成「無共用模組故無法收斂」是錯的（本鐵則最下方那句「引用例外時須逐條核對免罪理由
     是否真的適用」指的就是這種事）。(b)–(c) 真正的理由是**呼叫形狀與型別不同**：(b) 吃
     `List<UsIndexDailyHistory>`（desc）只回最新一期單值、(c) 吃 `List<IndexDailyRow>`（asc）
     逐點回整段序列；抽成共用 `List<BigDecimal>` primitive 技術上可行，**本組明文登記為已知技術債**，
     不是結構限制。（原本擋住 backend 內部合併的兩個理由中，「live 併入語意」那一半在 (b) 收斂後不再適用；「覆蓋率」那一半仍成立（(b) 只覆蓋 IXIC、(c) 現覆蓋 10 個指數），已含在上述呼叫形狀理由內。）
     **本組的等值強度高於 (1)(2)**：
     (a)(c) 本就是 BigDecimal 精確和後 `divide(window, 2, HALF_UP)`，Task 336 把 (b) 也改成同一路徑，
     三者等值**由構造保證**（同一批收盤、同一視窗、同一捨入；BigDecimal 加法可結合，累加方向不影響
     結果），不像 (1)(2) 仰賴「50 萬組樣本實測 0 次不一致」的抽樣論證。
     **另有一份非顯示用的第四處，刻意未收斂：** `BacktestService.buildUsMarketRegimes()` 也以 IXIC
     日線算 MA 餵進同一支 `evaluateMarket()`，但走 `RadarInputAssembler.assemble` →
     `computeFromSeries` → **`simpleMa`（double）**。收斂它必須改 `simpleMa`，而那一支服務全部個股、
     會翻動所有個股的 `action`／`score`，故 Task 336 明文留為範圍外。**殘餘分歧已量化**：兩條路徑
     double 累加方向相同（皆 desc、新→舊），故下段的重放結果直接適用——`price.compareTo(ma)`
     正負號翻動 0 日，2319 個可重放交易日中回測與 live 的美股 `regime` 0 日不同【**Requirement 83／Task 342 起不再成立**：量能兩欄已於該任務接進 production 與回測兩側，跨市場再多一個 applicability component。此結論只涵蓋 MA 路徑、**不再涵蓋量價欄**；後續重放或重跑 V13 校準須以升版後的實際欄位重新界定範圍】，分歧上限為 MA 的 0.01。
     **查這一組時 grep 必須用 `grep -ran "IXIC" backend/src/main/java/ bff/src/main/java/`**：
     只 grep `nasdaqSimpleMa`／`computeAllForNasdaq` 找不到 `BacktestService`（兩個識別字都沒有），
     而不加 `-a` 的 `grep -r` 會把部分 `.java` 判為 data 整檔靜默跳過。
     **不得沿用 (3) 或 (1)(2) 的原理由。** (3) 的「語意不同、含 live」在此不成立——
     `computeAllForNasdaq()` 刻意不併即時價（IXIC 無對應 Redis 即時報價來源，見
     `TechnicalIndicatorNasdaqTest` 的同名斷言）；(1)(2) 的「和除以 5 恆為第三位小數為偶數而碰不到
     HALF_UP 邊界」前提是台股收盤 `numeric(12,2)`，而 `us_index_daily_history.close_point` 是
     **`numeric(14,4)`** 且四位小數不是名目（實測 2559 筆 IXIC 日線中 2248 筆帶滿 4 位）。
     **收斂前的實際分歧（Task 336 實測，留作歷史證據）：** 收斂前 (b) 是 double 累加後
     `BigDecimal.valueOf(sum/days).setScale(2, HALF_UP)`，精確商恰為 `x.xx5` 時會與 (a) 差 **0.01**；
     2016-06-10~2026-08-14 的 2559 筆 IXIC 日線中 MA20 命中 2 日（2018-07-17、2025-12-22），
     MA5／60／240 各 0 日。因收盤價從未落在兩個候選 MA 之間（歷史最小 `|收盤 − MA|` 為 MA20
     `0.1502`／MA60 `0.2901`／MA240 `1.6999`，均為 0.01 的 15 倍以上），2319 個可重放交易日的
     `score` 與 `regime` 皆 0 日翻動，故 Task 336 不升 `RULE_VERSION`——但**援引的不是 Task 249**：
     顯示值 `usMarket.monthlyMa` 那 2 日確實會變，不滿足 Task 249 的「輸出完全相同」，也不滿足
     Task 281 的「不進 `MarketInput`」。Task 336 因此在 `spec/design.md` 的先例清單新增**第三條**
     判準（規則引擎輸出逐位不變、變動的僅是顯示值本身的捨入缺陷修正）。三條互斥、不得混用。
     **不得因此推論翻面「不可能」**：收盤價為 4 位小數而 MA 為 2 位小數，若某日收盤落在兩候選之間，
     `priceVsMa` 差值是 2×權重（MA240 達 30 分）、足以翻動 regime；那是經驗上未發生，不是結構上不可能。
     **台股那組（(1)(2)(3)）仍未收斂**，其正解仍是先決定「MA 要不要併 live」再統一
     `TechnicalIndicatorService` 的算術路徑，屬獨立任務——Task 336 刻意只改 `nasdaqSimpleMa` 一支，
     同類別的 `simpleMa`／`taiexSimpleMa`／`maAt` 三支 double 累加版維持不動。
   - **具名例外之三（Task 342 登記，狀態：併存，已量化確認同值）：IXIC 大盤「完成日量比」
     （`MarketInput.marketVolumeRatio`）有兩份實作。** production 走
     `TradingRadarMarketContextService.ratio()`，回測（`BacktestService.buildUsMarketRegimes()`）
     走 `RadarInputAssembler.volumeRatio()`。**兩支演算法已逐項比對確認相同**：lookback 20、
     最少 10 筆正成交量樣本、取中位數（偶數筆時 `divide(2, 8, HALF_UP)`）、最終
     `divide(median, 4, HALF_UP)`、分母一律排除最新日。IXIC 為指數、不存在股票分割還原問題，
     故無正確性風險。**為何 Task 342 沒有收斂：** 該任務的射程是「把已算出的量比接進評分」，
     其 spec 明文禁止把回測改呼叫 `resolveMarketFromRows`（不在授權範圍），且反向要求回測
     沿用既有的 `a.volumeRatio()`——那是為了同批消除「production 有值、回測傳 null」這個**更嚴重**
     的分岔（回測分支會在線上生效、回測不生效且無測試可抓）。收斂兩支 helper 屬獨立任務。
   - **具名例外之四（Task 356 登記，狀態：併存、刻意不合併）：ISO 週分桶有兩份實作**——
     `bff/.../stockanalysis/ChartSeriesAligner#weekly`（走勢圖週K，Task 355）與
     `backend/.../service/WeeklyBarAggregator#aggregate`（交易雷達週K，Task 356）。兩者的
     **分桶鍵逐字相同**（`WeekFields.ISO` 的 `weekBasedYear` ＋ `weekOfWeekBasedYear`，
     `open` 取該週最早交易日、`high`／`low` 取極值、`close` 與週日期取最晚交易日）。
     **免罪理由：** `bff` 是獨立 Maven artifact、其 `pom.xml` 不依賴 `backend`，兩者之間
     沒有共用程式模組；把 `ChartSeriesAligner` 抽成共用會讓 business-services 依賴 BFF 的
     display DTO（`PricePointDto`），違反本檔 §8 的相依方向——**收斂方向比重複更糟**。
     **五處刻意分歧**（不影響週界本身）：(a) BFF 的「週指標」是該週最後一個交易日的**日K**
     指標值，雷達是在週K 序列上**重算**；(b) 價基不同（走勢圖原始價、雷達還原權息）；
     (c) 進行中週：圖表要畫、評分排除；(d) `requestedStart` 起始週丟棄為 BFF 專有；
     (e) 壞資料週：BFF 整週丟棄，雷達逐欄 null ＋ `close` 缺值才丟整根。
     **同步機制：** 雙邊 Javadoc 互相指名為「必須同步的對應實作」，並由
     `WeeklyBarAggregatorTest` 與 `ChartSeriesAlignerTest` 各自以相同的週界案例
     （一般週、短週、ISO 跨年、單日成週）釘住，壞週案例則各自斷言刻意不同。
     完整脈絡見 `spec/design.md` 的「三軌持有期與真正的週K／日K 棒」小節。
   - **具名例外之五（Task 357 登記，狀態：併存、刻意不合併）：配息事件的「錨定日」
     （`anchorDate ＝ min(除息日, 除權日)`，Requirement 94 / Task 357.2c）有兩份實作**——
     (a) `backend/.../model/DividendDates#anchorDate`（canonical，吃 `LocalDate`；backend 內
     所有進入點——`StockDividendHistory#anchorDate()`、`DividendCurrentStateRepository` 的
     `Event`／`ProjectedEvent`／`ActiveFutureEvent`／`ActiveEventDetail` 四個 record、
     `DividendEventEvidenceResolver.Event`——一律委派它，**該 module 內只有這一份**）；
     (b) `external-materials-service/.../model/DividendDates#anchorDate`（同樣吃 `LocalDate`；
     三條抓取路徑 `client.DividendFetchClient`、`client.TaiwanOfficialDividendCalendarClient`
     與 `service.MarketDataFetchService` 都委派它）。
     SQL 側的 `LEAST(ex_dividend_date, ex_rights_date)`（`JdbcDividendEventEvidenceRepository`、
     `JdbcDividendCurrentStateRepository`、`StockDividendHistoryRepository` 的兩支 JPQL）語意與
     (a) 逐位相同（**是 `LEAST` 不是 `COALESCE`**），視為同一份規則在資料庫端的等價寫法，
     不另計為實作。
     **免罪理由：** (a)–(b) 是**建置結構**——`backend` 與 `external-materials-service` 是兩個
     獨立 Maven artifact，後者的 `pom.xml` 不依賴 `backend`，全 repo 三個 `pom.xml` 無
     aggregator、無共用程式模組，跨不過去（與具名例外之二 (a) 對 {(b),(c)}、具名例外之四
     同一條理由）。
     **不適用建置結構理由的那一組已於 Task 357 收斂，不列為例外：** ext 端原本在
     `client.DividendFetchClient`、`client.TaiwanOfficialDividendCalendarClient` 與
     `service.MarketDataFetchService` 各有一份等價的四行實作，三者同在
     `asset-external-materials-service` 這一個 artifact、同一個 Spring context，寫成
     「無共用模組故無法收斂」是錯的（正是本鐵則最下方那句「引用例外時須逐條核對免罪理由
     是否真的適用」要擋的事，與具名例外之二 (b) 對 (c) 同型）。已抽成 (b) 這一支純日期算術
     helper：放在新的 `model/` package 而不是 `client/` 或 `service/`，兩個 package 都往內
     依賴它，不必為了一個純函式讓 `service` 反過來依賴 `client`。backend 端同理，四個 record
     ＋ entity 的五份逐字相同實作已收斂成 (a)。
     **`min` 不是 `coalesce`，這是語意差異不是寫法偏好：** `coalesce` 取「第一個非 null」，
     在**兩欄皆有值且除權日較早**時會取到較晚的除息日，讓一個實際落在視窗內的事件被區間
     過濾排除——正是 Task 357 要消滅的那種靜默消失換個形狀。兩者只有在「至多一個非 null」
     或「純 null 檢查」時才等價，所以只用純配股（除息日 null）的案例測不出差別。
     （`spec/requirements.md` 的 357.3d-1 字面寫 `COALESCE(...)`「即 anchorDate 的落地形式」，
     與 357.2c 的 `min` 定義互相矛盾；以 357.2c 為準。）
     **同步機制：** 兩份的清單以本條為權威，(b) 的 Javadoc 指名 (a) 為「必須同步的對應實作」。
     兩份各以相同四個案例釘住（只有除息日／只有除權日／兩者皆有取較早／兩者皆 null 視為
     無日期）：`DividendAnchorDateLeastTest`（backend，直接呼叫 (a)，並以捕捉到的 SQL 字串
     釘住 `LEAST`）、`DividendDatesTest`（ext，直接呼叫 (b)，並以反射確認三條抓取路徑都委派它）。
     **任一側改動比較邏輯，兩側必須同 commit 跟上。**
   - **具名例外之六（Task 481 登記，狀態：併存、刻意不合併）：`news_headline.dedupe_key` 公式
     `sha256(source + "|" + url + "|" + category)`（UTF-8、小寫 hex）有兩份實作**——
     (a) `external-materials-service/.../service/NewsPoller#dedupeKey`（private static，寫入
     `news_headline.dedupe_key` 的一方）；(b) `backend/.../service/srpp/EventEvidenceCaptureService#dedupeKey`
     （SRPP 事件證據擷取以它重算 `NEWS_HEADLINE` 引用的鍵，再查 `news_headline.dedupe_key` 的唯一索引）。
     **免罪理由：** **建置結構**——`backend` 與 `external-materials-service` 是兩個獨立 Maven artifact，
     全 repo 三個 `pom.xml` 無 aggregator、無共用程式模組，跨不過去（與具名例外之四、之五同一條理由）。
     **同步機制：** 雙邊 Javadoc 互相指名為「必須同步的對應實作」；兩邊各以同一組三個黃金向量釘住——
     `ltn|https://news.ltn.com.tw/news/business/breakingnews/1|news`、
     `kr-index|https://finance.yahoo.com/quote/%5EKS11|kr-market`、
     `twse|https://www.twse.com.tw/zh/trading/foreign/bfi82u.html|twse-institutional`——ext 端
     `NewsPollerDedupeKeyTest`（以反射呼叫私有靜態方法，不為測試改 production 可見度）、backend 端
     `NewsHeadlineDedupeKeyTest`。**任一側改動公式，兩側必須同 commit 跟上**，否則合法引用會全數變成
     `CITATION_NOT_FOUND`。
   - **具名例外之七（Task 681 登記，狀態：併存、逐位元鏡像）：美股交易時段時間表 `UsSessionTimes`
     有兩份同 FQCN `com.steven.assets.service.srpp.us.UsSessionTimes`、逐位元相同的檔案**——
     (a) `backend/src/main/java/com/steven/assets/service/srpp/us/UsSessionTimes.java`（canonical 來源）；
     (b) `external-materials-service/src/main/java/com/steven/assets/service/srpp/us/UsSessionTimes.java`
     （鏡像，供 ext 的 `client.UsLiveQuoteFetcher` 以 `scheduledClose` 判定美股即時成交是否仍在當日收盤前）。
     類別為 `public final`、只依賴 JDK（`java.time`／`java.util`），不是 Spring bean。
     **免罪理由：** **建置結構**——`backend` 與 `external-materials-service` 是兩個獨立 Maven artifact，
     全 repo 三個 `pom.xml` 無 aggregator、無共用程式模組，且 external-materials 不得反向依賴 backend，
     跨不過去（與具名例外之四、之五、之六同一條理由）。
     **同步機制：** 與例外之四～六靠「雙邊互相指名＋各自測試」不同，本組是**機器強制的單向逐位元複製**——
     `scripts/generate-srpp-formula-v3.py` 只從 (a) 讀取並寫入 (b)，(b) 不得手改；`--check` 模式下
     (b) 缺檔、為 symlink 或位元組與 (a) 不符即以 `FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT` 失敗且不改寫任何檔案。
     (a)、(b) 兩份都列入 V3 `calculations.zeroTargetHighZoneExit.sourceSha256` 指紋，任一側變動都會改變
     規則包公式身分。**任何修改只改 (a)，再執行 `python3 scripts/generate-srpp-formula-v3.py --srpp-root <SRPP>`**；
     該腳本同時改寫 (b)、`spec/fixtures/srpp_formula_manifest_v3.json`、backend `SrppFormulaCatalog.java` 與
     `bff/src/main/resources/srpp/formula_manifest_v3.json`，這些產物必須與 (a) 同 commit，並接續 Task 504 的規則包
     身分／registry 發布鏈。漂移由 `scripts/check-srpp-report-authority.py`（`FORMULA_V3_SOURCE_IDENTITY` 步驟）
     與 `scripts/tests/srpp-formula-v3-test.py` 攔截；commit-msg hook 與 spec-check 不檢查此項。
   - **上述七組具名例外之外，不得再新增任何一份同義值的獨立實作**：新的同義值一律回到本鐵則。
     引用例外時須逐條核對免罪理由是否真的適用——Task 335 的 arch 稽核正是發現「(3) 的『含 live』
     理由對 IXIC 不成立」才揭出第二組；Task 342 的稽核則是發現量比欄同時被兩支 helper 餵養；
     Task 357 的稽核則是發現 `external-materials-service` 內部三處各有一份等價的錨定日實作，
     而它們同屬一個 artifact、「無共用模組」在那裡不成立（已收斂，見例外之五）。
5. **前端只 render，BFF 預先聚合 / 排序 / 過濾 / 計算 profit / profitRate 等衍生值。** Requirement 167／Task 458 是限縮例外：`RealizedGainView` 可只對已載入且依年度／市場篩選後的可見明細列做暫時日期排序；不得改變 BFF 回傳或資料語意，亦不得新增 API／BFF。Requirement 166／Task 457 與 Requirement 168／Task 459 是限縮的純顯示例外：`TransactionView` 與 `RealizedGainView` 可在已載入明細中依股票暫時篩選，範圍僅限目前年度／市場可見列，不改變 BFF 回傳或來源資料，亦不得新增 API／BFF。

---

## 4. External Materials Service `external-materials-service/`

### 4.1 目錄結構

```
external-materials-service/src/main/java/com/steven/assets/externalmaterials/
├── config/             # WebClient、Redis 連線
├── model/              # DividendDates 純算術；marketdata/ 放中立 quote/book/dividend/index/canonical DTO
├── client/             # PriceFetchClient、UsLiveQuoteFetcher、TwseInfoFetchClient、DividendFetchClient、ExchangeRateFetchClient、MacroDataFetchClient、NewsFetchClient、BotFxFetchClient、YahooFxFetchClient、FundNavFetchClient、FundDividendFetchClient
├── service/
│   ├── port/                  # 既有行情、radar、canonical store/cache、calendar/evidence 的窄介面
│   ├── PricePoller            # 原市場排程／台股十秒 dispatcher；只透過窄 ports
│   ├── ClosePersister         # 收盤 cron：寫 stock_price_history
│   ├── MarketClock            # isTwMarketOpen / isUsMarketOpen
│   ├── PriceCacheWriter       # 寫 Redis（封裝 key schema）
│   ├── IntradayHighLowTracker # 盤中 high/low 聚合
│   ├── FundNavPoller          # 每日 NAV cron
│   ├── FundNavSourceQuery     # fund_master 讀取 + fund_nav upsert（由 FundNavPoller / FundNavBackfillService 呼叫）
│   ├── FundDividendPoller     # 每日配息 cron
│   ├── FundNavBackfillService # 10 年回補
│   └── FundDividendBackfillService
└── controller/
    └── InternalPriceController # POST /internal/refresh、/internal/fund-nav/refresh、...

external-materials-service/src/main/java/com/steven/assets/service/srpp/us/
└── UsSessionTimes          # backend 同 FQCN 逐位元鏡像（§3.2 具名例外之七）；不在元件掃描範圍、非 bean
```

### 4.2 設計原則

- **僅內網暴露 `/internal/*`，不對前端或 host 開放。** business-services 透過 docker network 呼叫。
  具名唯讀 operation `/api/quotes` 與 `/api/quotes/one` 可由 `api-gateway:9090` 的 exact allowlist
  轉送，但 external-materials-service 本身不發布 host port；後端內部消費者仍走既有 Redis 直讀。
- **抓價邏輯不寄宿在 business-services。** 外部 API 限流／失敗不影響主系統。
- **寫入端：** Redis（live）+ PostgreSQL（歷史 / NAV / 配息）。
- **不持有業務邏輯。** 不知道 snapshot、不知道使用者持倉；只負責 fetch & store。

### 4.3 Redis Key Schema

| Key | 內容 | TTL | 寫入者 |
|-----|------|-----|--------|
| `price:{market}:{code}` | live JSON | 24h | `PriceCacheWriter` |
| `price:index:{market}` | Set，紀錄該市場所有有 cache 的 code | 24h | 同上 |
| `price:dayhl:{market}:{code}:{tradingDate}` | 該日最高/最低聚合 | 36h | `IntradayHighLowTracker` |
| `price:etfnav:{market}:{code}` | ETF 淨值／折溢價 JSON（Task 214） | 96h | `EtfNavCacheWriter`（由 `EtfNavPoller` 排程觸發） |
| `exchange-rate:session:USD:TWD` | eligible session heartbeat（UTC `Instant`、來源集合） | 10s | `ExchangeRateSpotCacheWriter`（Task 327） |
| `exchange-rate:spot:USD:TWD` | USD/TWD 最新買賣價、UTC timestamps 與內部 per-source watermark | 24h | `ExchangeRateSpotCacheWriter`（Task 327） |
| Channel `price-update` | Pub/Sub 推播 | — | `PriceCacheWriter` |

**`price:etfnav:*` 補充說明**

- **讀取端：** business-services 的 `PriceQueryService.getEtfNav(stockCode, market)` **只讀 Redis、刻意不 fallback DB**；查無回 `Optional.empty()` 是正常情形（個股本來就沒有淨值），不記 warn、不補 0、不做 ETF 白名單。其兩個業務消費端為 `ExcelExportService`（資產總覽匯出的淨值／折溢價欄）與 `TradingRadarService`（交易雷達「即時折溢價」欄，Task 320），兩者的美股衍生計算一律經 `EtfLivePremiumCalculator`。Task 349 另增加第三個**外部契約消費端**：external-materials-service 的 `PriceCacheReader` 為 `/api/quotes` 唯讀 join 同一 key，但只原樣轉交來源 `premiumDiscountPct`，不取 `nav`、不做美股反推；這是「官方來源欄位」而非上述 business 畫面衍生語意，兩者不得混用。
- **payload 欄位：** `stockCode` / `market` / `nav` / `premiumDiscountPct` / `navAsOf` / `source` / `updatedAt`。序列化設定為 `NON_NULL`，**null 欄位直接不出現於 JSON**（不是寫成 `null`）。`updatedAt` 為台北牆鐘的寫入時刻，讀取端不解析它。

```
{"stockCode":"0050","market":"台股","nav":105.57,"premiumDiscountPct":-0.35,
 "navAsOf":"20260812 13:31:00","source":"TWSE","updatedAt":"2026-08-12T13:31:12.345"}
```

- **`navAsOf` 有兩種格式，解析前先看 `market`：** 台股為 `yyyyMMdd HH:mm:ss`（證交所 `all_etf.txt` 的 `i`＋`j` 欄），美股為 `yyyy-MM-dd`（Yahoo 報價時點轉紐約當地日期）。`source` 對應為 `TWSE`／`Yahoo Finance`。
- **美股 payload 恆無 `premiumDiscountPct`：** Yahoo 未提供折溢價欄，寫入端刻意留 null 而非用 Yahoo 自己的 `regularMarketPrice` 反推——那與取用端該列顯示的即時價來源／時點不同（實測 VOO 相差 0.11%，使用者自行驗算會兜不攏）。故美股折溢價由取用端以「該列自己的市價」計算，保證列內自洽；台股則直接沿用證交所已算好的 `g` 欄，缺漏時留白**不反推**（Requirement 34／Task 259）。
- **TTL 96h 而非比照即時價的 24h 是刻意的：** 淨值一天只有一組有意義的值，且只在交易時段抓取。若只留 24h，週末與連假後的第一份匯出會整欄空白（週五最後一筆已過期）；96h 讓資料撐過週末＋一天連假。**代價是「Redis 裡有值」不等於「是今天的值」——判斷新舊一律看 `navAsOf`。**
- **排程節拍：** Task 349 起台股 `EtfNavPoller` 為 `0 1/2 9-13 * * MON-FRI`（Asia/Taipei），以奇數分鐘和偶數分鐘股價 producer 錯開；兩者都每 2 分鐘，且各自受 `MarketClock` 守門。公開 quote API 只新增 `premiumDiscountPct`，不輸出 `navAsOf`，所以其 `updatedAt` 仍只能解讀為 price 時點，不能推論折溢價新鮮度。

---

### Task402：external IO adapter 與生命週期

核心response/book reader、index ingestion/poller、dispatcher/poller、book writers、dividend sync與radar/calendar只依所需窄ports；現有PriceFetchClient、StockSourceQuery、PriceCacheWriter、canonical stores/caches直接實作，不新增第二套SQL/Redis writer。quote/batch/book/canonical/dividend/dayquote值及pure validity helpers向內搬，不以interface包裝後仍回傳concrete adapter nested records。相同值只保留一份，各named price writer不合成泛用寫入器；legacy deprecated provider不重新接回production。

technical沿既有FubonMarketDataPort／FubonTechnicalCachePort，Attempt/Group/Document/Read/Write與manifest屬中立值；outer Redis codec承擔JSON/persisted-format/canonical-hash，core不import client.FubonMarketJson，不為純codec另造IO介面。v1 bytes/hash/CAS/期限維持相容。

Java index與stock SSE各持自己的run/cancel/open/body/worker；只共用純16KiB UTF-8 line/frame reader與有限transport helper。headers10秒/connect5秒，成功SSE無整段壽命timeout；舊run只能清自己的資源。normalized HTTP在讀取中封頂2MiB與30秒總deadline。index repair只保留最高committed canonical/generation/needsRepair單一state，舊completion不得清新state；canonical返回前必已commit，Redis一律使用DB回傳值。GET仍僅cache candidate→DB驗證，不repair、不外呼。

### 4.4 Docker 外部 API Gateway `api-gateway/`

`api-gateway` 是獨立、非 root、deny-by-default 的 Nginx image，host 唯一 mapping 為
`127.0.0.1:9090:9090`。它轉送十九條 exact route：十八條唯讀 GET（quotes 兩條到 BFF，BFF 再讀 external service 原始快取；
 market-index、assets/latest、USD/TWD、market-analysis/today、portfolio-advice/latest、交易雷達 `today` 列表／`stock` 明細、configured-admin 交易紀錄、global 交易日曆、global commodity batch（既有 persisted WTI／BRENT／GOLD 聚合）與 SRPP 共用計算結果（Requirement 163）及 SRPP LLM 按需唯讀 API（Requirement 171）亦到 BFF；
其餘唯讀端點由 Requirements 79／86／111–113／118／163／171／174／175、Tasks 338／347／376–378／383／452–454／467／472／473 新增；assets/latest、portfolio advice、兩支雷達及交易紀錄不帶 `email` 時解析 configured admin（Requirement 140 起可另帶 `email` 選擇該帳號），日曆不選 tenant）＋ 一條寫入 POST
（`/api/public/crawler-data/rescan` 到 BFF，Requirement 71／Task 329；唯一有外部抓取副作用的
例外，經 business 端 30 秒全域 Redis 冷卻節流）；其餘回 `404`，同 exact path 非合法 method 回 `405`。
Tailscale Serve 只掛相同十九條 exact path，包含公開 USD/TWD 匯率與第六條寫入路由；禁止
root／`/api/` proxy、Funnel、自簽憑證與另加 OAuth。十九條 path/method 必須與版本控管的完整
OpenAPI 3 契約機械對齊；Swagger 文件須由該 YAML 重產並在每次 9090 API 修改時覆寫 SRPP 標準文件，但文件本身不新增 9090 route。

### 4.5 Fubon Broker Service `fubon-broker-service/`

```text
fubon-broker-service/
├── Dockerfile                 # Python3.13；runtime linux/amd64
├── requirements.txt           # exact-pinned dependencies
├── src/fubon_broker_service/
│   ├── app.py                 # FastAPI HTTP/組裝層；Task461 後十九條 exact internal routes，docs/openapi關閉
│   ├── config.py              # lazy mounted-file config；不把secret傳core
│   ├── redaction.py           # secret／raw identity消毒
│   ├── ports.py               # Task401：每個consumer所需的窄唯讀Protocol
│   ├── captures.py            # Task401：中立capture；raw/token/account不進repr
│   ├── request_context.py     # Task401：monotonic deadline＋不可復活cancel
│   ├── request_contract.py    # Task401：64KiB與各路由strict parser，無ASGI/SDK依賴
│   ├── sdk_gateway.py         # 最外層SDK/session/native slots/quota；實作Protocol
│   ├── normalization.py       # 純日期／身分／欄位轉換
│   ├── numeric.py             # canonical decimal與exact integer
│   ├── accounting_normalization.py # 同次來源身分與日期先驗
│   ├── portfolio.py / trades.py / bank_balance.py / settlement.py / realized_gain.py
│   ├── quotes.py / etf_holdings.py / dividends.py / technical_indicators.py
│   └── taiex_index_stream.py / stock_push_stream.py / stock_push_events.py
└── tests/                     # fake SDK；不需要真人憑證
```

Task401的新增中立檔名可採等價內層命名，但依賴方向與責任不可合併回concrete SDK。Service只依窄Protocol；只有app與outer adapter知道SdkGateway。capture／exception／pure raw helper中立化，raw帳戶、token、payload不repr、不跨adapter。Python不連PostgreSQL/Redis、不反向呼叫Spring，也不取得資產writer。

- Task461 後十九條 exact internal surface：GET health/config、POST portfolio/trades/bank-balance/settlement/realized-gains read、POST tw-quotes/etf-holdings/dividends/technical-indicators/intraday-technical-indicators/stock-basic/intraday-candles/intraday-volumes/historical-daily-candles、GET indices SSE、POST stock subscriptions、GET stock SSE。除了health外維持既有internal-token/config gate；新增的 basic/candles/volumes/daily-candles/intraday-technical-indicators 同樣只在 Docker network token gate 內，不增加host/public path或通用proxy。
- 所有SDK用途僅帳務／成交紀錄／行情唯讀與市場訂閱，不import或封裝order／改撤單／轉帳／圈存；憑證無可驗證唯讀能力則disabled/fail closed。市場client與session只在官方初始化成功後使用。
- 每個query有同一deadline/cancel，最多5個真正在途native call；caller取消不能提前釋slot。quote最多100admitted `(purpose,code)` keys（排隊＋執行），20logical worker；caller timeout而native未結束時連key都保留，不能新開同key。accounting5/s、history60/min、quote240/min與429都在actual native dispatch前共同重驗及記帳，包含auth retry，不在等slot前先reserve。Task408 技術路徑為 `BATCH_SIZE=3`、two workers、symbol dispatch≥3.1 秒；90 秒僅新 job admission，已 admitted job 不因之取消；每 symbol 在 SDK start 前必保留 technical 70 秒＋ticker/candles 各8秒的86秒 deadline，Python aggregate 60秒／Java technical transport70秒。Task461 current-state override：technical（含既有 D/W 及 1／5 分鐘 KDJ／MACD／BBANDS）、ticker、intraday-candles、intraday-volumes 與 historical-daily-candles 的 actual SDK starts（含每次 authentication retry）共同受 rolling-60s ≤60、外層 history 60/min、五個 blocking slot 和 429 stop-run 約束；每次 start 必同時通過 market-data 與 history gate，兩個上限不可相加。這只覆寫 Task408／425 的 rolling-60s ≤38 數值，其他 job admission、scope、86 秒 deadline reserve、aggregate deadlines、blocking slots 及 429 stop-run 行為保留。Task425 的兩條排程使用固定 30 檔雷達集合，超限為 RADAR_LIMIT_EXCEEDED、零 SDK call、不得 partial 或 round-robin；429 或 RATE_LIMITED 會停止當輪且 Java 不重試。
- indices與stock各run有不可復活cancel及自己的connection/worker/subscription。晚connect不得subscribe，舊callback/finally不影響新run；ASGI不等同步symbol驗證，connect5秒/cleanup2秒有界，native未結束持續計容量。
- Compose維持linux/amd64、無host port、asset-net、non-root/read-only/tmpfs/drop capabilities。SDK安裝媒介／secret不入Git/build context；hash驗證後runtime package可在image。只有Python可掛SDKsecret，Java只掛shared token目錄。
- business-services擁有帳務 owner/transaction；external-materials 擁有 market DB/Redis 唯一 writer。Task405 使 settlement 與 realized-gains normalized batch 都有 strict boolean `accountBindingExplicit`，同批 selector/selected/raw 一致才 true；缺欄或 false 只能純讀、不得寫個人資料，raw 仍不跨 Python。Task394／395 的本機投影均已規格化為可驗收目標；Task406 來源報表延後且不影響兩者。

### 4.6 Yuanta Broker Service `yuanta-broker-service/`（scaffold，尚待官方帳號啟用）

```
yuanta-broker-service/
├── Dockerfile                 # Python 3.13 multi-stage；runtime platform linux/amd64
├── .dockerignore              # 排除 DLL／憑證等 SDK 安裝媒介與 secrets
├── requirements.txt           # exact-pinned runtime dependencies（含 pythonnet）
├── src/yuanta_broker_service/
│   ├── app.py                 # exact internal routes（14 支）；關閉 docs/redoc/openapi
│   ├── config.py              # mounted-file config state（lazy、fail closed）
│   ├── security.py            # internal token constant-time verify＋redaction
│   ├── sdk_gateway.py         # pythonnet/clr 載入 YuantaSparkAPI.dll；集中 raw→normalized 映射
│   └── models.py              # normalized decimal-string wire DTO
└── tests/                     # FakeYuantaSparkGateway；永不需要真實憑證
```

- 元大官方提供兩套 API：**SPARK API**（`pythonnet` + .NET 8 CoreCLR，官方文件列出 Linux 登入簽章）與**舊版 OneAPI／YuantaOneCom**（COM + .NET Framework 4.5.2，僅限 Windows）。本服務只能用 SPARK API；OneAPI 無 Linux/Docker 路徑，禁止整合。
- 唯讀：只允許查詢類（帳務 6 支、行情 5 支、回報 1 支）與 `Subscribe*`／`Unsubscribe*`；**禁止** import 或呼叫任何下單／改單／刪單／`SendFutureCombined`／`GetFutDepositOptimum`（全專案鐵則，見 CLAUDE.md〈券商 API 只能查詢，不得交易〉）。
- `YuantaSparkAPI.dll` 無公開直鏈可供 build time 雜湊釘選，與 Fubon 官方 wheel 不同；DLL／憑證一律由使用者依官方申請流程取得後掛載 `secrets/yuanta/`，不得進 image/build context。
- Compose 固定 `platform: linux/amd64`、無 host port、只接 `asset-net`、non-root/read-only/tmpfs/drop capabilities。`YUANTA_ENABLED=false`（預設）時 process 仍 healthy、狀態 `NOT_CONFIGURED`，不拖垮既有 stack。
- **本次任務不建立 Java 消費端**：無具體功能要消費這些查詢前，不預先蓋 `integration/yuanta` proxy 層（YAGNI）；日後有功能需要時，比照既有 `integration/fubon` 慣例新增。

## 5. Frontend `frontend/`

### 5.1 目錄結構

```
frontend/
├── index.html
├── vite.config.js
├── nginx.conf
├── package.json
└── src/
    ├── App.vue                   # Sidebar 導覽 + router-view
    ├── main.js                   # bootstrap + Element Plus + Pinia
    ├── router/index.js           # 全部 route 定義
    ├── stores/assetStore.js      # Pinia 全域狀態
    ├── api/index.js              # Axios instance + 所有 API 方法
    ├── components/               # 跨 view 共用元件
    │   ├── StockAnalysisDialog.vue
    │   ├── TaiwanMap.vue
    │   └── UsFlag.vue
    └── views/                    # 頁面元件（一頁一檔）
        ├── DashboardView.vue
        ├── SnapshotListView.vue
        ├── SnapshotFormView.vue
        ├── SnapshotDetailView.vue
        ├── AssetHistoryView.vue
        ├── RealizedGainView.vue
        ├── ExchangeRateView.vue
        ├── TradingCalendarView.vue
        ├── StockMonitorView.vue   # 含「觀察清單」「警示條件」兩個 tab
        ├── WatchStockView.vue
        ├── StockAlertView.vue
        ├── GdpTwseView.vue
        ├── BankSettingsView.vue
        ├── BrokerSettingsView.vue
        ├── DepositTypeSettingsView.vue
        ├── MarketTypeSettingsView.vue
        ├── TransitFundTypeSettingsView.vue
        ├── FundSettingsView.vue
        └── BackupRestoreView.vue
```

### 5.2 前端慣例

| 項目 | 慣例 |
|------|------|
| View 命名 | `{Domain}View.vue`（PascalCase） |
| 元件命名 | PascalCase（透過 unplugin-vue-components 自動匯入 Element Plus） |
| Composition API | 全面使用 `<script setup>` |
| Auto-import | `ref` / `computed` / `watch` / `onMounted` 等不需手動 `import`（unplugin-auto-import） |
| API 呼叫 | 一律經 `api/index.js` 的 axios instance；不允許 view 內 `fetch()` |
| API 路徑 | 一律 `/api/bff/{page-name}/...`；**不允許**直接打 `/api/{resource}` |
| 狀態 | 跨頁共享 → Pinia `assetStore`；頁面內局部 → `ref` / `reactive` |
| 圖表 | ECharts via `vue-echarts`；不引入其他圖表庫 |
| 日期格式化 | `dayjs`；數字格式化 `numeral` |
| 拖曳排序 | `sortablejs` |

### 5.3 Router 規則

| Path | View | 備註 |
|------|------|------|
| `/` | redirect → `/dashboard` | |
| `/dashboard` | DashboardView | |
| `/snapshots` | SnapshotListView | |
| `/snapshots/new` | SnapshotFormView | 必須定義在 `:id` 之前 |
| `/snapshots/:id` | SnapshotDetailView | |
| `/snapshots/:id/edit` | SnapshotFormView | |
| `/history` | AssetHistoryView | |
| `/realized-gains` | RealizedGainView | |
| `/exchange-rate` | ExchangeRateView | |
| `/trading-calendar` | TradingCalendarView | |
| `/stocks` | StockMonitorView | 含 `?tab=watch` / `?tab=alerts`；舊路徑 `/watch-stocks`、`/stock-alerts` 自動 redirect |
| `/gdp-twse` | GdpTwseView | |
| `/settings/banks` | BankSettingsView | |
| `/settings/brokers` | BrokerSettingsView | |
| `/settings/deposit-types` | DepositTypeSettingsView | |
| `/settings/market-types` | MarketTypeSettingsView | |
| `/settings/transit-fund-types` | TransitFundTypeSettingsView | |
| `/settings/funds` | FundSettingsView | |
| `/settings/backup-restore` | BackupRestoreView | |

---

## 6. 規範文件 `spec/`

```
spec/
├── requirements.md       # 201 個 Requirements（最新編號為 214，136–140 間為並行 worktree 保留跳號）
├── design.md             # 架構圖、ERD、Service 職責、Sequence
├── tasks.md              # 索引（Task 1–228、264–267、269–292、297–309、311–342、344–390、393–398、416）＋尚未歸檔的 201 起區段；Task 417、459、460、466、467 僅有獨立任務檔，不追加索引
├── tasks/                # 任務檔
│   ├── README.md         # 自足任務檔規範
│   ├── archive/          # Task 1–200 歷史，已凍結
│   └── tNNN_<slug>.md    # 新制自足任務檔（Task 201 之後）
└── steering/             # 長期 context（每次對話皆載入）
    ├── product.md        # 產品定位 / 使用者 / 範圍
    ├── tech.md           # 技術棧 / 版本 / 慣例
    └── structure.md      # 本檔
```

> **新任務不要追加進 `tasks.md`。** 一任務一檔 `spec/tasks/tNNN_<slug>.md`，內容須自足到
> 「只讀那一支檔就能實作」。規範與範本見 [tasks/README.md](../tasks/README.md)。

### 6.1 何時動 spec？

| 變更類型 | 是否必須更新 spec | 應更新哪些檔 | 需過 `/spec-review` |
|----------|-------------------|--------------|---------------------|
| 新增 Entity / 改資料模型 | ✅ | requirements + design + 任務檔 | ✅ |
| 新增 API endpoint | ✅ | design + 任務檔（若新功能也要 requirements） | ✅ |
| 新增前端頁面 | ✅ | requirements + design（含 route 表）+ 任務檔 | ✅ |
| 修正商業邏輯 bug | ✅ | requirements（補 AC 或更新既有 AC）+ 任務檔 | ✅ |
| 純 CSS / 樣式 / typo / import 整理 | ❌ | commit 訊息加 `[skip-spec]` | ❌ |
| 長期不變的技術選型 / 目錄結構 | ✅ | steering 對應檔（本文件等） | ❌ |

審查產出 findings 清單（critical／major／minor），**不打分數、不設通過門檻**；critical 與 major 修完即可進入實作，minor 可留待後續。連續 3 輪仍在爭同一件事則停下來問人，不要無限迴圈。

---

## 7. 命名 / 規範速查

| 範疇 | 慣例 |
|------|------|
| Package 根 | `com.steven.assets`（business-services 與 BFF 共用） |
| Package 根（external-materials） | `com.steven.assets.externalmaterials`；另有兩個刻意位於此根之外的 package：(1) `com.steven.assets.fubonhistoricalbackfill`（opt-in 歷史回補的獨立 `@SpringBootConfiguration` 入口，明確 `@Import`、不做元件掃描）；(2) `com.steven.assets.service.srpp.us`（只放 `UsSessionTimes` 鏡像，須與 backend 同 FQCN 才能逐位元相同，見 §3.2 具名例外之七；不在 `@SpringBootApplication`（`com.steven.assets.externalmaterials`）掃描範圍內，類別為純 JDK、非 bean，只以靜態呼叫使用） |
| 資料庫表名 | `snake_case` 單數（`asset_snapshot`、`stock_holding`、`fund_master`） |
| 欄位名 | DB `snake_case`、Java `camelCase`（透過 `@Column` 對應或預設 mapping） |
| Liquibase changelog 路徑 | `backend/src/main/resources/db/changelog/...`（含主檔 `db.changelog-master.yaml`） |
| API URL 大小寫 | `kebab-case`（`/api/market-data/...`、`/api/bff/snapshot-form/...`） |
| Java enum 值 | `UPPER_SNAKE_CASE`；DB 存 enum 一律 `EnumType.STRING` |
| 金額單位 | `BigDecimal`（不用 `double` / `float`） |
| 時間欄位 | `LocalDate`（日期）/ `Instant`（時間戳）；wall-time 帶市場時區由 service 層處理 |

---

## 8. 模組界線與相依方向（不可違反）

```
frontend ──► bff ──► business-services ──► postgres
                          │
                          ├──► redis ◄── external-materials-service ──► (external APIs)
                          │              └────────────► postgres (fund_nav / stock_price_history / ...)
                          └──► fubon-broker-service ◄── external-materials-service
                                      │                 （external-materials 主動 pull normalized API／SSE response）
                                      └──► Fubon API

api-gateway:9090／Tailscale exact public quotes ──► bff
                                                     ├──► external-materials（Requirement 108 raw 19 欄 Redis quote；Requirement 109 五檔 dedicated Redis/DB pure read）
                                                     └──► business-services（走勢／五檔 proxy／ETF 成分／readonly 股利與分時資料）
```

**禁止：**
- ❌ frontend 直接打 business-services、external-materials-service 或 fubon-broker-service
- ❌ business-services 直接打外部行情 / NAV / 配息 API（一律經 external-materials）
- ❌ external-materials-service 反向呼叫 business-services
- ❌ 任何 service 透過券商 API／SDK 下單、買賣、改單、撤單或重送委託（含 fubon-broker-service）
- ❌ fubon-broker-service 寫 PostgreSQL／Redis、以 HTTP POST／callback 反向呼叫任一 Spring service，或把 proprietary SDK raw data／secret／account payload 跨出 adapter
- ❌ 任何 service 跨層直接讀對方資料庫表（除非由 SDD 明確設計）

**Task 417 的唯一明文化例外：** `external-materials-service` 僅可由 `ExternalApiErrorLogWriter` 對
`api_error_log` 做 parameterized JDBC `INSERT`，獨立 transaction、固定 `FUBON_API`、由 catalog composite FK
驗證 source/key/api_name，保存 external 自己的 Java diagnostic renderer 產生之完整可用非敏感 message/stacktrace；
renderer 須對該 service runtime 已知 secret exact value 及 credential、token、certificate、raw account／identity、
raw payload 的敏感 key-value 做 replacement，不能仰賴 Python adapter 的 redactor；不得 `SELECT`／`UPDATE`／`DELETE`、
不得碰其他 business table、不得反向 HTTP 呼叫 business-services。此例外不適用於任何其他 service、table、
資料用途或 broker callback。

### Requirement 190／Tasks 492、494 AI 判斷流程觀測例外

使用者明確要求今日不修改 SRPP 專案、規則、validator、prompt、排程或遠端 skill；本次保留原金融 OpenAPI `docs/openapi/docker-external-api.yaml` 與三份金融 Swagger 的完整 bytes／PublishedSwaggerIdentity，金融 renderer 僅以 `--check` 驗證。唯一新增 exact `POST /api/srpp/ai-flow/events` 由獨立 `docs/openapi/ai-flow-observation-api.yaml`（Task492 1.0.0；Task494 1.1.0）及 `docs/openapi/9090-ai-flow-observation.md` 提供完整閉合契約，獨立 renderer 只寫 asset-management；不偽設雲端環境、不覆寫 SRPP。兩份 YAML 分別解析 local refs，paths 不相交且 operationId 全域唯一；原金融24＋觀測1的 union 是 gateway／catalog 唯一精確集合25 method/path pairs（20 GET、5 POST），Tailscale24 handlers。此限縮例外優先於本文件較早的單一 YAML／三份重產要求；所有金融路由與 schema 仍依原契約。

AI觀測 producer token 與金融／寄信憑證分離；未授權及配置缺失在任何 owner／DB／error-ingest I/O 前拒絕，整條觀測 ingress 所有結果排除 API error ingestion，仍保留 route 身分及最小操作日誌。瀏覽器只經新 ADMIN 專屬 `/api/bff/ai-flow/...`；不直讀來源檔或DB。Codex/Claude、period/reportSlot/automationId、sourceKind及event/status/relationship為閉合互通協定碼，不是可管理投資業務分類。兩新表的 immutable canonical JSON與查詢identity索引列是具名歷史snapshot正規化例外；不存可導出的state、duration或layout。每日流程按台北 report_date 只保留今天及前89天，DB禁止過期重灌／任意UPDATE／未過期DELETE，正常資料庫備份原僅排除這兩新表的data（Requirement 192／Task 498 起，Drive 備份另排除 SRPP 報告計算 base／package 兩表的 data，當時為四表；Task 542 再排除美股 report package／watch transition 的 data，現為六表，全部 schema 與 canonical US watch import／state 及其他原有金融 data 仍保留）。獨立host背景collector只讀公開trace，現有LLM金融排程不新增回報呼叫／等待，SRPP詳細接入另日進行。

ADMIN 前端 `/ai-flow` 對應 AiFlowView，API均由自己的 BFF 讀同源業務流程記錄；只呈現實際公開動作、真實配對耗時與來源缺口。

Task494延續觀測例外：period=ALL/MORNING/NOON/US及reportSlot=09:05/12:00/11:40/22:00為closedprotocol codes，只有新增22:00↔(Codex,22-00)施雙向sourcebinding；既有TW各層相容範圍保留。原金融contract與路由bytes不變，observer契約獨立升1.1.0；仍不修改SRPP或增加LLM記錄等待。

Task501 為使用者具名授權的狹義例外：observer 契約升 1.2.0，START event 可帶閉合 `toolCall` 保存公開工具名稱及經憑證樣式遮蔽後的原始參數；一般 Node/detail、圖與 tooltip 一律不載入參數，ADMIN 僅能經同源 BFF 逐節點 no-store read。此改動同步統一 Swagger 身分與 SRPP consumer metadata／bundle authority，但不改 SRPP policy 文字、prompt、validator、排程或 LLM 等待行為；Task494 的 1.1.0 為歷史敘述。

Task504 將 observer 契約升至 1.3.0，僅讓 `consumer=Codex`、`sourceKind=CODEX_ROLLOUT`、collector grant 的公開 START 工具事件攜帶顯式 choiceSet；它不是私有 LLM reasoning，無公開 trace exporter 已標記的候選資料就不推測。raw candidate input 只能是已審核、bounded 的公開工具參數字串，不能為 object、array 或私密推理；一般流程圖資料僅讀 summary，完整候選參數與既有工具參數都只能由 ADMIN 同源逐節點 no-store read 取得；圖上須同時顯示採用與未選擇分支但不含參數。任何 Swagger／consumer authority 變更都必重新產生 rule-bundle hash；跨 repo identity 只可寫入乾淨受管理的 SRPP feature worktree，9090 的交易日驗證仍須在實際時段唯讀執行。此變更不改 SRPP policy、prompt、validator、排程或 LLM 等待行為。

### Requirement 191／Task 497 SRPP fail-closed 決策投影與逐檔事實 API 修訂

金融OpenAPI升1.26.0，exact `GET /api/public/srpp/order-plan`、`GET /api/public/srpp/symbol-rule-facts`令financial=26（22GET/4POST）。Task504 後 AI觀測現為獨立1.3.0/一POST，gateway/BFF catalog/統一Swagger唯一union=27（22GET/5POST）；mail共用prefix故Tailscale=26 handlers。每條路徑exact allowlist，拒root、`/api/`、wildcard、matrix及descendant。

兩GET精確綁ACTIVE owner、consumer、tradingDate、reportSlot、policyBundleSha256、swaggerSha256與calculationRunId，只讀既有immutable schemaVersion1 FINAL package；禁止新計算、外呼、refresh、DB/Redis/error-ingestion寫、producer、notification/mail/reservation/交易，也不改package output、consumer schema、manifest、registry或SRPP runtime。eligible leg只為module data.legs BUY/SELL、台股→TW/美股→US，NONE排除；legId=`moduleId.index`，未知market/action上游502。A2 universe是eligible TW legs投影，非input field，只由content hash保護；input hash只identity-bind且不含/保護universe。v1無capacity evidence所以零capacity reflow/遞補；A1 root無quoteCapture，每leg只有`inputBundleJcs.sources[sourceId].quote`、sourceVector `validation=VERIFIED`、market/symbol、price/amount精確同源且sourceRevision=vector revision才有typed QUOTE receipt quoteCapture，否則全null；A1 fixed defensive（BUY zero/null、SELL frozen-only、REDUCE唯一base unit）。A2 facts恰12筆無重名固定順序；七個exact radar/quote mapping僅在`validation=VERIFIED` vector+SHA/capturedAt matching SOURCE receipt可AVAILABLE，overheat只在五項AVAILABLE時依frozen pure rule產出BOOLEAN/NONE/AVAILABLE，否則null NOT_EVALUATED，四筆固定null NOT_EVALUATED；不推斷action/policy。P2/revision、client risk、SRPP adoption均不在本輪；不改prompts/schedules/validators，另立任務才可採納API。

Task 626（order-plan v2）例外：僅在 query 明帶 `projectionVersion=SRPP_ORDER_PLAN_PROJECTION_V2` 時，`order-plan` 可做請求時重算（套用 consumer 申報且經門檻重放核對的風險模式、D-230 報價缺口腿以 `recalculateModuleForRefresh` 重跑原計算器、依序扣 `pooledPostBuyHeadroom`、重算限價），並只限 `PriceQueryService.getLiveBatch`／`getEtfNav`、`MarketDataService.getQuoteDetail` 與既有富邦凍結擷取的唯讀快取讀取，每次最多 25 讀、35 分鐘截止後零讀；仍禁止 vendor refresh、crawler、券商、任何 DB／Redis 寫入、producer、notification、reservation 與交易，回應仍為 `REPORT_RECOMMENDATION_ONLY`。未帶該參數時維持上段 v1 規則。


### Requirement 197／Task 526 最新成交展示例外

使用者明確要求共用分析視窗的成交價直接沿富邦→Redis→全站共用 SSE 更新。僅限 StockAnalysisDialog 的獨立「最新成交」展示 state 可讀既有 livePriceStream 的 validated tuple 與同一 stream cache，直接顯示 provider 的價格／漲跌／漲跌幅／來源／時間；不新增 SSE、API、vendor I/O 或計算。此 state 與 quoteDetail 完全分開、各標來源時間，原 summary 的成交明示「快照成交」。前述完整單一來源 canonical snapshot 規定繼續約束 quoteDetail／levels／內外盤，不得逐欄混接 SSE，不改公開回應、估值、策略、警示或交易。無當日合法即時資料時明示等待／真 close 狀態，不以五檔快照補裝即時。

Task 664 的具名收盤來源例外限美股完成日摘要／逐日序列、US capture 及其指定雷達。僅 external-materials 背景流程可讀取外部來源，business 經唯讀 port 讀取已存的 srpp_us_price_basis_evidence 及收據，由 service 驗證並套用現有還原因子。其他消費者及台股 D-222 的 VOO 專用路徑保持原本來源。
