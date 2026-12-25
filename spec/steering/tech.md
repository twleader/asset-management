# Tech Steering — 資產管理系統

> **用途：** 本文件由 AWS KIRO SDD 在每次對話中載入，提供「技術棧、版本、慣例、開發指令」的長期 context。`design.md` 描述具體架構決策，本文件描述穩定的技術選型與工作流。

---

## 1. 系統組成（五個 service + 兩個 datastore）

| 元件 | 技術 | Port | 對外 | 角色 |
|------|------|------|------|------|
| **Frontend** | Vue 3 + Vite 5 + Element Plus + Nginx | 80 | ✅ | SPA；十九條 external-only API 明確回 404 |
| **API Gateway** | Nginx Alpine（non-root） | 9090 | ✅（僅 `127.0.0.1`） | Docker 外部十九條 exact route（十八 GET ＋ 一 POST）唯一入口；每條須有完整 OpenAPI 3 契約 |
| **BFF** | Spring Boot 4.1.1 + Spring Cloud Gateway | 8080 | ❌ 僅內網 | 前端應用 API 入口；一頁面一 controller |
| **Business Services（backend）** | Spring Boot 4.1.1 + Spring Data JPA | 8080 | ❌ 僅內網 | 領域邏輯、JPA 持久化 |
| **External Materials Service** | Spring Boot 4.1.1 + WebFlux | 8080 | ❌ 僅內網 | 抓股價／NAV／配息／匯率，寫 Redis & DB |
| **PostgreSQL** | postgres:16-alpine | 5432 | ✅（debug） | 主資料庫 |
| **Redis** | redis:7-alpine（AOF + LRU 256MB） | 6379 | ❌ | Live 行情 cache + Pub/Sub channel |

**容器化：** 全套 `docker-compose.yml` 一鍵啟動，網路 `asset-network`，volume `asset-postgres-data` / `asset-redis-data`。

**對外連線方向：**
```
Browser ──► nginx:80 (Frontend) ──► bff:8080 ──► business-services:8080 ──► postgres:5432
                                                                       └─► redis:6379  ◄── external-materials-service
                                                                                       (TWSE / FinMind / NASDAQ / FundClear / IMF)
Host tools ──► 127.0.0.1:9090 (API Gateway) ─┬──► bff:8080
Tailscale ──► HTTPS :9090（僅十九條 exact path）──┘
                                                     bff:8080 ──► business-services:8080
                                                         └──► external-materials-service:8080（僅 `/api/quotes*` raw 19 欄讀取）
external-materials-service ──銀行交易時段每 2 秒──► redis:6379（USD/TWD session heartbeat + spot）
```

`/api/quotes` 與 `/api/quotes/one` 仍是同名的兩條 9090 exact route；Requirement 108 只將其 upstream
改為 BFF 公開市場聚合。BFF 讀 external-materials 的 raw Redis quote，其他四頁籤資料經 business
唯讀 API 取得；不得讓 Tailscale／gateway 直達 external-materials，也不得在這兩條路徑讀取個人資產資料。

---

## 2. Backend 技術棧

### 2.1 執行環境

- **Java：25 LTS**（三個 JVM 模組 compiler/release 與容器 build/runtime 均為 25；Task 491）
- **Spring Boot：4.1.1**（指定 stable line；不宣稱官方 LTS）
- **Maven：3.9.11**（路徑 `/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn`）

### 2.2 主要依賴（business-services + bff + external-materials-service 通用）

| 依賴 | 用途 |
|------|------|
| `spring-boot-starter-webmvc` | MVC controller |
| `spring-boot-starter-data-jpa` | ORM |
| `spring-boot-starter-validation` | DTO 驗證 |
| `spring-boot-starter-data-redis` | Lettuce 連線、Pub/Sub |
| `spring-boot-starter-webflux` | WebClient（外部 API）、SSE |
| `spring-cloud-starter-gateway-server-webflux`（僅 BFF，Cloud 2025.1.3） | 路由 |
| `postgresql` | JDBC driver（runtime） |
| `spring-boot-starter-liquibase` | DB schema migration |
| `poi-ooxml` 5.3.0 | Excel `.xlsx` 匯出 |
| `lombok`（Boot BOM 管理） | `@Data` / `@Builder` 等 |

### 2.3 DB 慣例

- **`ddl-auto: none` + Liquibase 全管控。** 任何 schema 變更必須走 changelog；不靠 Hibernate 自動建表。
- **存 enum 一律用 `@Enumerated(EnumType.STRING)`**（事實上多數已改為 `String` + 動態主檔表）。
- **金額：`BigDecimal`**，scale 視欄位而定（價格 4、單位數 6、台幣金額 2）。
- **日期：`LocalDate`**（不存時間）；時間戳：`Instant`。
- **時間點欄位：** 資料庫一律 `timestamptz`，entity 一律 `Instant`。對外輸出時以 `MarketZones.toTaipei` 轉為台北時間；`lastTriggeredAt` / `triggeredAt` 以 `MarketZones.toLocal(market, …)` 轉為該股市場當地時間（TW、US、UK 分別為 `Asia/Taipei`、`America/New_York`、`Europe/London`）。
- **JVM 預設時區 = `Asia/Taipei`（Requirement 53 / Task 252）：** 三個 JVM 容器由 compose 的 `TZ` 環境變數設定，PostgreSQL 由啟動參數設定。其語意是「沒有顯式指定 ZoneId 的呼叫落在哪裡」——切換前為 UTC，是全系統唯一沒有人想要的時區。涉及「交易日／今日」的判定一律走 `MarketZones.today(market)`，禁用裸 `LocalDate.now()`。

### 2.4 啟動指令（本機開發）

```bash
# 後端（business-services，port 8080）：先安裝共用模組 common，再啟動
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -f common/pom.xml install
cd backend
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn spring-boot:run

# external-materials-service 相同；bff 不依賴 common，直接 cd 進去執行

# 建置與測試從根目錄執行，會一併建置 common
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -f pom.xml -pl backend -am test
# common 的內容或介面變更時必須提高版本號，並同步兩個服務的依賴版本（所有 worktree 共用 ~/.m2）
```

---

## 3. Frontend 技術棧

### 3.1 執行環境

- **Node.js：v22.21.0**（透過 nvm 安裝於 `/Users/steven/.nvm/versions/node/v22.21.0/`）
- **Vite：5**（dev port 5173）

### 3.2 主要依賴

| 依賴 | 用途 |
|------|------|
| `vue` ^3.5 + `vue-router` ^4.4 | SPA 框架 |
| `pinia` ^2.2 | 全域狀態 |
| `element-plus` ^2.8 + `@element-plus/icons-vue` | UI 元件庫 |
| `echarts` ^5.5 + `vue-echarts` ^7 | 圖表 |
| `axios` ^1.7 | API 呼叫 |
| `dayjs` ^1.11 | 日期處理 |
| `numeral` ^2.0.6 | 數字格式化 |
| `sortablejs` ^1.15 | 拖曳排序 |
| `unplugin-auto-import` ^0.18 | 自動匯入 `ref` / `computed` / `watch`（無需手動 `import`） |
| `unplugin-vue-components` ^0.27 | Element Plus 元件自動匯入 |

### 3.3 啟動指令

```bash
cd frontend
/Users/steven/.nvm/versions/node/v22.21.0/bin/node \
  /Users/steven/.nvm/versions/node/v22.21.0/bin/npm run dev
# 或直接執行 vite：
/Users/steven/.nvm/versions/node/v22.21.0/bin/node ./node_modules/.bin/vite
```

---

## 4. 外部資料來源（External APIs）

由 `external-materials-service` 集中呼叫，business-services 不直接打外部 API。

| 來源 | 用途 | 認證 | 備註 |
|------|------|------|------|
| **TWSE mis API** | 台股盤中 live | 無 | `o`/`z` 欄位；`z=-` 一律 skip write（不寫 `o`/`y` 推估值），保留上輪真實 cache；Redis 空時由 `PriceQueryService` fallback `stock_price_history` 昨收 |
| **TWSE FMTQIK** | 台股大盤月報 + 假日表 | 無 | 用於 GDP-TWSE 圖、交易日曆 |
| **TWSE BWIBBU** | 台股股利率 | 無 | 取代 Yahoo Finance（已停用） |
| **FinMind** | 台股盤後收盤、TaiwanStockDividend、TaiwanETFHoldings | `FINMIND_TOKEN`（Bearer） | 未設 token 仍可匿名（限流） |
| **NASDAQ `/info` + `/historical`** | 美股 live（2026/04 起 `/info` 不再回 open） | 無 | 須加 User-Agent |
| **CNBC `restQuote`** | 美股 live | 無 | 只採盤中 `REG_MKT` 即時成交；成交量可能不是全市場數字 |
| **NASDAQ `/dividends`** | 美股股利歷史 | 無 | |
| **FundClear nav-profit / fund-info** | 信託基金 NAV + 配息（offshore / onshore 兩組 endpoint） | 無 | DTO 欄位名分流（`organizeCode` vs `orgId`） |
| **MoneyDJ** | FundClear 失敗時的 fallback | 無 | |
| **台灣銀行牌告 CSV** | USD/TWD 等即期買賣價 | 無 | external-only；台銀優先，Task 327 於台銀交易時段更新 USD/TWD live cache |
| **兆豐銀行牌告 API** | USD/TWD 等即期買賣價 | 無 | external-only；台銀失敗時第一備援，Task 327 於兆豐交易時段更新 live cache |
| **Yahoo FX** | USD/TWD 中間價備援 | 無 | 兩家銀行皆失敗時才用，`buy=sell=mid` 且公開 API 標 `INDICATIVE` |
| **FinMind TaiwanExchangeRate** | 匯率歷史／收盤後對帳 | `FINMIND_TOKEN`（可匿名但限流） | 17:00 寫 `exchange_rate_history`，不負責 2 秒 live cache |
| **IMF DataMapper** | 台灣 / 韓國人均 GDP（`NGDPDPC`、`NGDP_RPCH`） | 無 | GDP-TWSE 圖 |
| **Google Drive（rclone `gdrive-crypt`，crypt 加密）** | DB 備份目的地：My Drive 根層 `asset-management-backup/<yyyy-MM-dd>/`，日期子目錄直接可見 | `~/.config/rclone/rclone.conf` 的 `[GoogleDriver]`（`scope=drive`、無 `root_folder_id`）＋`[gdrive-crypt]`（`remote=GoogleDriver,root_folder_id=<PINNED_ACTIVE_ID>:`、`directory_name_encryption=false`） | source 熱重載、唯一 active root ID gate；DB/API `folder` 類型不變，檔名及內容仍加密 |
| **Google Drive（rclone `GDriveOutput`，`scope=drive`、未加密）** | 匯出檔案輸出目的地（**附加副本**，本機照寫不變） | **同一份** `~/.config/rclone/rclone.conf` 的 `[GDriveOutput]` | read-only 掛入 **business-services ＋ external-materials-service**；per-process `RCLONE_CONFIG` 指向 `/tmp` 可寫副本（token 續期需寫回）。Requirement 50 / Task 245 |

> **單一 config 檔的已知取捨（使用者明示的決定）**：`~/.config/rclone/rclone.conf` 同時含
> `[GoogleDriver]`（Task 468 起 `scope=drive`，備份底層）／`[gdrive-crypt]`（crypt 層，含解密密碼）／
> `[GDriveOutput]`（`scope=drive`，輸出用），且**同一份掛入 business 與 ext 兩個容器**。
> 代價是 `external-materials-service`（全 stack 唯一對外打第三方者：TWSE／NASDAQ／FinMind／新聞爬蟲）
> 也讀得到備份的 OAuth refresh token 與 crypt 解密密碼。原設計為分離兩份以避免此擴權；
> 改為共用是為省下第二份檔案的維護與搬機成本，且實測兩個 remote 為**同一個 Google 帳號**
> （`rclone about` 的 Total／Used 一致），分離的實際收益本就有限。
>
> **若要復原隔離**：host 上仍保留 `~/.config/rclone/rclone-gdrive-output.conf`（只含 `[GDriveOutput]`），
> 把 compose 兩處掛載改回它、`RCLONE_CONFIG` 改回 `/etc/rclone/rclone-output.conf`
> （**Task 247 後掛載粒度已是目錄，復原成單檔掛載會重新引入下述 dangling inode**），
> 並把兩支 client 的 `CONFIG_SOURCE` 改回該路徑即可。
>
> **掛的是目錄不是單檔（Requirement 52 / Task 247）**：compose 兩處為 `${HOME}/.config/rclone:/etc/rclone:ro`。
> `rclone config` 寫設定是「寫新檔＋rename」，**單檔掛載下替換後容器內舊 inode 會 dangling**——
> 2026-07-28 實測兩容器皆 `stat` 看得到（`links=0`）而 `cat` 回 `ENOENT`，症狀是「設定明明在卻說找不到」，
> 且讓「去 host 重新授權」對執行中的容器完全無效。**這是常態不是例外**：rclone 每次續期 token 都重寫 config，
> 當天 15:30／15:53／16:02 三次，最後那次在容器 recreate 後 1 分鐘內就讓掛載又 dangling。
> 掛目錄後新檔即時可見；但**若 `~/.config/rclone` 目錄本身被替換**（`mv` 重建、還原備份、換機）仍會 dangling。
>
> **config lifecycle 依用途分流，不可再一概寫成 startup-only**：Drive 輸出用的兩支 `GDriveOutput`
> client（`RcloneClient`／`ProcessGdriveUploader`；Task 443）與 DB 備份專用 `BackupService`（Task 388）
> 都在操作前重讀 source bytes，以各自 last-loaded source fingerprint 判斷是否原子熱重載自己的 `/tmp` writable snapshot；
> host 修正設定內容或重新授權後，下一次操作自動載入，無須 recreate。Task 468 的 DB 備份在 crypt 操作前
> 另驗 source `[GoogleDriver] root_folder_id` 缺席／空、raw `GoogleDriver:` 唯一 active direct child exact `asset-management-backup/`，其 ID 與獨立釘選及 crypt `root_folder_id` 相同；crypt `directory_name_encryption=false` 使第一層 `yyyy-MM-dd/` 明文可見。2026-10-02 active ID `15oHMo5komrikQJaEiQ3INLqOGrs7IZUV`，同名 trashed ID `1GAqLTijmplfLgPYvltVO3-1uQpQAgz9Y` 不得混用。失敗時不碰 crypt、不建備份根、不清索引。
> source 必須實際讀取，不得以 `ls` 或 writable snapshot 的 mtime 代替。
>
> **`[GDriveOutput]` 的 token 必須含 `refresh_token`**：缺了的話 access_token 一過期（實測約 1 小時）即回
> `token expired and there's no refresh token`，且**無法自動續期**——2026-07-28 的實際事故。
> 陰險之處是重新授權後的一小時內一切正常，故自檢 L2 直接檢查該鍵是否存在，不倚賴連線探測。
>
> **修法只有這一個實測有效**（當天裸 reconnect 連兩次失敗、換新 client id 也無效，加上這個參數一次成功）：
> ```
> rclone config reconnect GDriveOutput: --drive-auth-url "https://accounts.google.com/o/oauth2/auth?prompt=consent"
> ```
> **為什麼裸 `reconnect` 無效**：Google 對已授權過的組合跳過同意畫面、只發 access token；
> 判斷指標是授權過程**有沒有停下來讓你按「繼續／允許」**——3 秒內 `Got code` 就是沒拿到。
> **為什麼換一組新 client id 也無效**：Google 的授權記錄綁的是「**應用程式**」（＝OAuth 同意畫面），
> 同一個 GCP 專案下的所有 client 共用同一個同意畫面，換 client 仍被視為同一個已授權的應用程式。
> 另一條路是到 https://myaccount.google.com/permissions 撤銷該**應用程式**再授權，但當天在該頁找不到對應項目。
> **撤銷是否生效的判斷法**：撤銷會立即 revoke 已發出的 token，故 `rclone lsd "GDriveOutput:<存在的目錄>"`
> 會由成功轉失敗；**但 access_token 自然過期後症狀相同**，此判斷法只在 token 未到 `expiry` 前有效。
>
> **兩個 remote 的 OAuth client 來源不同，這是誤判來源**：2026-07-28 事故當下 `[GDriveOutput]` 帶自訂
> `client_id`／`client_secret`，請求算到自有 GCP 專案，該專案未啟用 Drive API →
> `Error 403: Google Drive API has not been used in project 1098468643583`；而 `[GoogleDriver]`（備份）
> 走 rclone 內建公用 client，同一晚照常成功——於是「備份好好的，所以 Drive 沒問題」。
>
> **最終組態（2026-07-28 19:35 起）**：`[GDriveOutput]` ＝ **自訂 client**（GCP 專案 1098468643583，
> **Drive API 已啟用**）＋ `scope=drive` ＋ **含 `refresh_token`**；`[GoogleDriver]` 維持內建 client。
> 中途曾短暫改走內建 client（15:53–19:19）以繞開 403，但**內建 client 配額全球共享**——實測補跑八頁時
> 三頁回 `rateLimitExceeded`，間隔 60–90 秒才成功；改回自訂 client 後專屬配額生效，補跑不再撞。
> **改用自訂 client 必須同時滿足四件事**：該 GCP 專案啟用 Drive API、OAuth 同意畫面**已發布**
> （停在「測試」的 refresh token 7 天即失效）、授權時**帶 `prompt=consent`** 以取得 refresh_token
> （見下條，這是最難的一關）、選對 Google 帳號。**四項於 2026-07-28 均已實測滿足**
> （同意畫面為 `In production`）。發布狀態的欄位位置：新版 **Google Auth Platform → Audience →
> Publishing status**（改版後已搬離 Overview 頁，舊文件寫的「OAuth 同意畫面」頁已不存在）。
>
> **`configReady` 是啟動時判定一次、失敗永不重試的旗標**：一旦啟動當下讀不到 config，該容器
> **整個生命週期**的 Drive 同步都被跳過。實測 2026-07-28 16:02:25 ext 啟動、16:02:26 讀 config 失敗、
> 16:02:29 host 檔被 rclone 改寫——business 逃過、ext 靜默失效。
> **症狀會偽裝成「Drive 還在收檔案」**（xlsx 由 business 上傳照常出現），只有爬蟲 JSON 停更。
> 故**改 host config 與 recreate 容器不可同時進行**：改 config → 驗 `refresh_token` → 等 host 檔穩定
> → 再 recreate business 與 ext → restart bff。

---

## 5. 關鍵架構決策（穩定不變的部分）

> 這些是「不會輕易改動」的決策；具體實作細節請見 `design.md`。

### 5.1 微服務切分

- **business-services 不打外部行情 API。** 全部委派給 `external-materials-service` 寫 Redis / DB，business-services 只讀。
- **BFF 為前端唯一入口。** 前端不直接打 business-services；所有 `/api/*` 經 BFF 路由。
- **Docker 外部 API 只經 9090 exact allowlist。** BFF 與 external service 不發布 host port；host 只綁
  loopback `127.0.0.1:9090`，current allowlist 精確為十六支 GET：`/api/quotes`、`/api/quotes/one`、
  `/api/public/market-index`、`/api/assets/latest`、`/api/public/exchange-rate/usd-twd`、
  `/api/public/market-analysis/today`、`/api/public/portfolio-advice/latest`、
  `/api/public/trading-radar/today`、`/api/public/trading-radar/stock`、
  `/api/public/transactions`、`/api/public/trading-calendar`、`/api/public/commodity-prices`、`/api/public/srpp/daily-context`、`/api/public/srpp/calculation-context`、`/api/public/srpp/calculations`、`/api/public/srpp/market-facts`、`/api/public/srpp/completed-technicals`、`/api/public/srpp/technical-series`，以及唯一一支 POST `/api/public/crawler-data/rescan`。
  Tailscale Serve 只掛相同十九條 method/path，不使用 root／`/api/` proxy、Funnel 或公網 listener。
  每一支掛載到 9090 的 API 都必須在同一 task/commit 具備完整 OpenAPI 3 operation，gateway 與
  `docs/openapi/docker-external-api.yaml` 的 method/path 集合必須以 contract test 雙向精確相等；
  Swagger UI／YAML 本身不掛到 9090。
- **一個前端頁面對應一個 BFF controller（或 route）。** 即使是純 passthrough 也要有自己的 route（如 BankSettings）。

### 5.2 Live 行情走 Redis + SSE

- **Cache：** generic `price:{market}:{code}`（JSON，TTL 24h — 確保「今日撈到過真實 z 後就持續活著直到被覆寫」）由 `external-materials-service` 寫入：台股 known-open 每 10 秒為 Fubon → TWSE MIS → Yahoo，美股每分鐘同時查詢 Nasdaq／CNBC／Yahoo，英股維持每 2 分鐘。五檔另用 `price:quote-detail:{market}:{code}`（TTL 24h）且只由 canonical order-book row 寫入，不進 generic index／SSE。
- **來源優先語意：** 全域順序 `FUBON > TWSE > Yahoo > other` 僅比較同一個完整且可驗證的 fact。generic 台股 LIVE 在富邦 SDK 240/min、每十秒最多 40 code 的 bounded-fair cursor 下，未獲本輪 Fubon admission 的 code 視為 Fubon 本輪暫不可用，才依 `MIS → Yahoo` fallback；已選 candidate 的固定順序仍為 Fubon → MIS → Yahoo。五檔 MIS 沒有完整同時間 snapshot，只允許完整單一來源 `FUBON_BOOKS → YAHOO_TW`、絕不混拼。Task 409 session reference 是 qualified-fact exception：只有 exact TWSE MIS 同日 `d/y`，Fubon `previousClose`／Yahoo 不是此 fact 的候選。
- **Pub/Sub：** Redis channel `price-update`；business-services 透過 `RedisMessageListenerContainer` 訂閱 → fan-out 到 `Sinks.Many<String>` → SSE endpoint `/api/market-data/prices/stream`。
- **前端：** `EventSource('/api/market-data/prices/stream')`，初始 GET 一次後改走 SSE，不再 polling。
- **Fallback：** Redis miss → `stock_price_history` 最近一筆收盤。

### 5.3 排程

| Cron | 時區 | 內容 | 所在 service |
|------|------|------|--------------|
| 每 10 秒（TW 09:00–13:30 週一～五） | Asia/Taipei | 台股 live Fubon → TWSE MIS → Yahoo → generic Redis；五檔同輪 FUBON_BOOKS → YAHOO_TW canonical snapshot | external-materials |
| `0 1/2 9-13 * * MON-FRI`（實際守門 09:01–13:29） | Asia/Taipei | 台股 ETF 官方 iNAV／折溢價 → `price:etfnav:*`（獨立每 2 分鐘，不再與十秒股價 producer 做奇偶分鐘錯開） | external-materials |
| `0 * 9-16 * * MON-FRI`（實際守門 09:30–16:00，提早收盤日至 13:00） | America/New_York | 美股 live Nasdaq／CNBC／Yahoo 並行，採成交時間較新者 → Redis（含 EST/EDT 切換） | external-materials |
| 13:35 收盤後 | Asia/Taipei | 台股收盤寫 `stock_price_history` | external-materials |
| 16:05 收盤後 | America/New_York | 美股收盤寫 `stock_price_history` | external-materials |
| 每日 09:00 | Asia/Taipei | 抓 `fund_master` 啟用基金 NAV、配息 | external-materials |
| 每日 | — | 警示觸發歷史輪替（保留 30 天） | business-services |
| `0 30 15 * * MON-FRI` | Asia/Taipei | 台股交易日 → `<yyyy-MM-dd>/asset_daily_tw_*.dump`（DB folder=`daily`） | business-services |
| `0 0 7 * * TUE-SAT` | Asia/Taipei | 前一美股交易日 → 台北執行日 `<yyyy-MM-dd>/asset_daily_us_*.dump`（DB folder=`daily`） | business-services |
| `0 0 5 * * SUN` | Asia/Taipei | 每周備份 → `<yyyy-MM-dd>/asset_weekly_*.dump`（DB folder=`weekly`） | business-services |

### 5.4 備份／還原

- **工具：** `pg_dump` / `pg_restore` + `rclone gdrive-crypt`，皆透過 `ProcessBuilder` 呼叫。
- **備份 config lifecycle：** `/etc/rclone/rclone.conf` 是唯讀 source、`/tmp/rclone.conf` 是 writable snapshot；每個 workflow 依 source SHA-256 熱重載。`[GoogleDriver] root_folder_id` 缺席／空，raw `GoogleDriver:` 真是 My Drive 根層；`[gdrive-crypt] remote=GoogleDriver,root_folder_id=<PINNED_ACTIVE_ID>:` 且 `directory_name_encryption=false`，實際 crypt 讀寫固定 active ID、日期目錄保持明文，檔名／內容加密。copy／list／delete 前完整列舉唯一 active exact root direct child，與獨立 pin 及 crypt remote ID 三方比對。`folder` 為 DB／API 類型，`manual` 接受 `asset_manual_` 及 `asset_auto-pre-restore_`；實體路徑只依 filename 日期。sync／rotate 刪除前從完整日期清單選最新且仍有 DB DATE row 的檔作動態錨，經 crypt 讀 PGDMP header，無錨即不刪；舊 `BACKUP_KNOWN_ARCHIVE_FOLDER/FILENAME` 僅可選相容，不作必要部署 pin。DB COMMIT ACK 不明須回「結果未定」並停止後續刪除／覆寫，直到唯讀對帳。入口 reload 不消耗 auth recovery；後續 auth failure 且 source 再次 changed 才可消耗一次。`GDriveOutput` 另依 Task 443 熱重載，不用備份 gate。
- **保留代數（DB `backup_setting` 表單列）：** daily 50 / weekly 5 / manual 5（自救點不計入）。
- **儲存設定當下立即套用 retention**，不等下一次排程。
- **還原流程：** 自動先建 `asset_auto-pre-restore_*.dump` 自救點 → 跑 pg_restore → 前端遮罩 → HikariCP 自動重連。

### 5.5 SSE / Stream 注意事項

- nginx `/api/market-data/prices/stream` 必須設 `proxy_buffering off`，否則 SSE 被卡住。

---

## 6. 開發工作流（強制 SDD）

### 6.1 SDD 順序（第 4 步為實作前閘門）

```
1. spec/requirements.md     →  User Story + Acceptance Criteria
2. spec/design.md           →  架構 / 資料模型 / API 設計
3. spec/tasks/tNNN_*.md     →  建立自足任務檔（規範見 spec/tasks/README.md）
4. spec 對抗式審查          →  /spec-review（產出 findings，不打分數；critical／major 修完即可開工）
5. 實作程式碼
```

第 3 步：Task 201 起的新任務一律建立獨立自足任務檔 `spec/tasks/tNNN_<slug>.md`；`spec/tasks.md` 已降為索引，Task 1–200 凍結於 `spec/tasks/archive/`。

第 4 步：審查必須由**另一支 subagent** 執行（作者自審等於沒審），並先跑 `scripts/spec-check.sh` 取機械證據——編號撞號／重號、Liquibase changeset 版號碰撞與冪等性、spec 宣稱的測試類是否存在、文件計數漂移。

**Commit-msg hook：** `scripts/git-hooks/commit-msg` 檢查 staged 變更是否觸及 controller / model / dto / views / router / db changelog / bff，若有則強制同 commit 必須含 `spec/` 變更。

> hook 與第 4 步是**兩個不同的閘門**。hook 只驗「`spec/` 有沒有被碰」，改個錯字就過關，且觸發清單漏了 `service/`、`repository/`、`external-materials-service/**`（Task 195 的排程漂移就漏過去了）。內容正確性一律由 `/spec-review` 負責。

**首次安裝（每個 clone / worktree）：**
```bash
git config core.hooksPath scripts/git-hooks
```

**例外：** 純樣式 / typo / import 整理 → commit 訊息加 `[skip-spec]`。

### 6.2 不允許的 shortcut

- ❌ `git commit --no-verify`（除非緊急且事後補 spec）
- ❌ Enum 寫死業務分類（銀行、券商、存款類型、市場類型）
- ❌ 跨資料表冗餘儲存同一事實（除歷史快照凍結值）
- ❌ 前端直接打 business-services（必須走 BFF）
- ❌ 同義欄位走不同 service API（必須收斂到同一支）

### 6.3 環境變數（`.env`）

| 變數 | 用途 |
|------|------|
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | DB 連線 |
| `DB_HOST` / `DB_PORT` | 由 compose 注入（postgres / 5432） |
| `REDIS_HOST` / `REDIS_PORT` | 由 compose 注入（redis / 6379） |
| `FINMIND_TOKEN` | FinMind Bearer token（選填，未設則匿名） |
| `BUSINESS_SERVICES_URL` | BFF 路由目標（compose 設 `http://business-services:8080`） |
| `RCLONE_CONFIG` | business 與 ext 皆為 `/etc/rclone/rclone.conf`（host `~/.config/rclone` **目錄**唯讀掛入 `/etc/rclone`，值指向其中的 `rclone.conf`；掛目錄而非單檔的理由見 §4 的 Task 247 條）。實際 rclone 皆以 per-process 覆寫指向 `/tmp` 可寫副本（token 續期需寫回）：`BackupService` 的 `/tmp/rclone.conf` 在啟動及每個 backup remote workflow 依 source fingerprint 熱重載；Drive 輸出的 `/tmp/rclone-output.conf` 仍只在各 client 啟動時複製、執行期不重讀 |
| `GDRIVE_OUTPUT_REMOTE` | Drive 輸出用的 remote 名稱（預設 `GDriveOutput`）；需先由使用者以 `rclone config create GDriveOutput drive scope=drive` 建立（**`scope=drive` 是必要的**——`drive.file` 只看得到 rclone 自己建的檔案，列不出使用者手動建的目錄）。**現行為自訂 OAuth client**，授權時務必帶 `--drive-auth-url "…?prompt=consent"`（否則拿不到 refresh_token，見 §4）。Requirement 50 / Task 245、Requirement 52 / Task 247 |

---

## 7. 測試與品質

- **後端單元測試：** `spring-boot-starter-test`（JUnit 5 + Mockito）；目前覆蓋率非強制門檻，重要 service 應有測試。
- **前端：** 暫無自動化測試框架；以手動 + Element Plus 元件穩定性為主。
- **Lint / Format：** 後端依 IDE 預設；前端使用 Vue 預設規則，無 ESLint 強制。
- **建置驗證：** `mvn package` 須通過；前端 `vite build` 須通過後才可 commit。

---

## 8. 部署模式

- **目標環境：** 個人 Mac / NAS / 自架 Linux server，本機 Docker。
- **入口：** `docker compose up -d`（讀 `.env`）。
- **資料持久化：** named volumes `asset-postgres-data`、`asset-redis-data`。
- **備份目的地：** My Drive 根層 `asset-management-backup/<yyyy-MM-dd>/`，日期從備份 filename 的台北 `yyyyMMdd` 嚴格取得；`gdrive-crypt:<yyyy-MM-dd>/<filename>`，第一層日期資料夾在 Drive UI 明文可見，檔名和內容加密。DB/API `folder` 仍是 daily／manual／weekly／monthly 類型，sync／rotate／restore 依 filename 日期定位；一次性 cutoff `2026-09-29` 以前的十筆 DB row 保留為 frozen legacy，不還原、不清索引、不輪替且不計 active retention；已搬六筆與未來新備份為 DATE。未列 DB 的 33 筆舊檔留原位、不另建 `legacy/`（Task 468）。備份加密 remote 與未加密匯出 `GDriveOutput:` 共用 config 但不合併；共用憑證代價及復原見 §4。
- **不規劃：** Kubernetes、雲端託管、多區域、CI/CD pipeline（目前手動部署）。

### Requirement 190／Tasks 492、494 AI 判斷流程觀測例外

使用者明確要求今日不修改 SRPP 專案、規則、validator、prompt、排程或遠端 skill；本次保留原金融 OpenAPI `docs/openapi/docker-external-api.yaml` 與三份金融 Swagger 的完整 bytes／PublishedSwaggerIdentity，金融 renderer 僅以 `--check` 驗證。唯一新增 exact `POST /api/srpp/ai-flow/events` 由獨立 `docs/openapi/ai-flow-observation-api.yaml`（Task492 1.0.0；Task494 1.1.0）及 `docs/openapi/9090-ai-flow-observation.md` 提供完整閉合契約，獨立 renderer 只寫 asset-management；不偽設雲端環境、不覆寫 SRPP。兩份 YAML 分別解析 local refs，paths 不相交且 operationId 全域唯一；原金融24＋觀測1的 union 是 gateway／catalog 唯一精確集合25 method/path pairs（20 GET、5 POST），Tailscale24 handlers。此限縮例外優先於本文件較早的單一 YAML／三份重產要求；所有金融路由與 schema 仍依原契約。

AI觀測 producer token 與金融／寄信憑證分離；未授權及配置缺失在任何 owner／DB／error-ingest I/O 前拒絕，整條觀測 ingress 所有結果排除 API error ingestion，仍保留 route 身分及最小操作日誌。瀏覽器只經新 ADMIN 專屬 `/api/bff/ai-flow/...`；不直讀來源檔或DB。Codex/Claude、period/reportSlot/automationId、sourceKind及event/status/relationship為閉合互通協定碼，不是可管理投資業務分類。兩新表的 immutable canonical JSON與查詢identity索引列是具名歷史snapshot正規化例外；不存可導出的state、duration或layout。每日流程按台北 report_date 只保留今天及前89天，DB禁止過期重灌／任意UPDATE／未過期DELETE，正常資料庫備份原僅排除這兩新表的data（Requirement 192／Task 498 起，Drive 備份另排除 SRPP 報告計算 base／package 兩表的 data，現為四表；schema 與其他金融 data 仍保留）。獨立host背景collector只讀公開trace，現有LLM金融排程不新增回報呼叫／等待，SRPP詳細接入另日進行。

Task494延續觀測例外：period=ALL/MORNING/NOON/US及reportSlot=09:05/12:00/11:40/22:00為closedprotocol codes，只有新增22:00↔(Codex,22-00)施雙向sourcebinding；既有TW各層相容範圍保留。原金融contract與路由bytes不變，observer契約獨立升1.1.0；仍不修改SRPP或增加LLM記錄等待。

Task501 為使用者具名授權的狹義例外：observer 契約升 1.2.0，START event 可帶閉合 `toolCall` 保存公開工具名稱及經憑證樣式遮蔽後的原始參數；一般 Node/detail、圖與 tooltip 一律不載入參數，ADMIN 僅能經同源 BFF 逐節點 no-store read。此改動同步統一 Swagger 身分與 SRPP consumer metadata／bundle authority，但不改 SRPP policy 文字、prompt、validator、排程或 LLM 等待行為；Task494 的 1.1.0 為歷史敘述。

Task504 將 observer 契約升至 1.3.0，僅讓 `consumer=Codex`、`sourceKind=CODEX_ROLLOUT`、collector grant 的公開 START 工具事件攜帶顯式 choiceSet；它不是私有 LLM reasoning，無公開 trace exporter 已標記的候選資料就不推測。raw candidate input 只能是已審核、bounded 的公開工具參數字串，不能為 object、array 或私密推理；一般流程圖資料僅讀 summary，完整候選參數與既有工具參數都只能由 ADMIN 同源逐節點 no-store read 取得；圖上須同時顯示採用與未選擇分支但不含參數。任何 Swagger／consumer authority 變更都必重新產生 rule-bundle hash；跨 repo identity 只可寫入乾淨受管理的 SRPP feature worktree，9090 的交易日驗證仍須在實際時段唯讀執行。此變更不改 SRPP policy、prompt、validator、排程或 LLM 等待行為。
