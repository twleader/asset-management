# [t668] 富邦策略 00865B 已確認出借股數納入 SRPP 持有與估值

**對應 Requirements:** Requirement 68（最新資產）、163（計算來源一致性）、187（台股報告計算包）、224（富邦出借確認）
**前置任務:** t659、t662
**Liquibase changeset:** 無

## 背景

身為持有人，我要在兩軌早午報看到富邦策略 00865B 現股加上已確認出借未還的合計持有，國泰緊急子帳獨立。此前儀表板已計入，LatestAssetsService 卻只提供現股，使日報低估總資產與策略市值，缺口失真。本任務在此標的與用途取代 Requirement 224 原先維持 9090／SRPP 現股口徑的限制。不改其他標的、原始庫存、交易、快照存檔、成本損益或已封存的報告。

## 要做什麼

- [x] 668.1 在 business 服務層共用唯讀投影，套用到 GET /api/assets/latest 及背景指定 owner 版本。只經 repository 讀該 owner 已選快照的 fubon_lent_holding，依 broker code fubon 取得 id，僅處理台股 00865B 富邦單一正現股列的部分出借。確認快照、代號、券商、確認時間與正版本、整數現股等於 reference_cash_shares、出借正整數及未要求重核。無登錄或已清零維持原狀。正餘額待重核、基準不符、缺唯一可核對的富邦現股列（含全出借無現股）、缺估值基礎或身分矛盾一律不得提供錯誤完整總額，最新資產沿用聚合失敗 500 ProblemDetail 並具名提示核對，背景計算不可採用。不得跨 owner、跨快照、跨市場、跨券商推論或在 GET 刷新行情。
- [x] 668.2 snapshot.stocks 的 StockSnapshot 僅於有效補計列成對新增選填正整數 cashShares、lentShares。shares 為兩者合計，非可賣量，禁止將出借加入任何賣出依據。成本、損益、報酬率、配息及交易欄位保留現股事實。以原列正 currentValue 按合計股數與現股比換算快照市值（BigDecimal，分，HALF_UP）。依 holdingId、代號、市場、原股數核對唯一 liveAssets.stocks 列，shares 同合計，liveValue 用原即時正價乘合計股數取整元 HALF_UP，無價且原為 SNAPSHOT_VALUE 時採補計後快照金額，保持來源及時點。快照 totalStockValue、totalAssets 與即時 liveStockValue、liveTotalAssets 各自只加新舊差額一次。不修改 entity 或其他頁面 DTO 內容。更新金融 OpenAPI 至 1.33.0、契約測試及三份 Swagger，路由不變。
- [x] 668.3 SrppReportAssetRevision、SrppPackagePublisher、SrppDailyContextReadService 的同 owner 靜態複核與擷取共用同一快照投影，禁止讀取即時行情做靜態比對。既有 SrppSnapshotRevision 的資產欄位及算法不變，使用補計後的股數及市值。報告完整快照身分含拆分，異動拒用舊包。D238Subaccounts 及 ALLOCATION_GAP 按原規則分開國泰、富邦。現行 D-238 且分帳核實時，DecisionInputCaptureAdapter 的策略 00865B Symbol.currentValue 只採富邦市值，排除國泰緊急市值一次，令 D-130 的達標、排序與容量採同基準。總資產、債券總值仍含兩者各一次。分帳不可核對維持阻擋。保留原目標、限額、交易權限及純讀限制。
- [x] 668.4 同步 SRPP 的資產對帳、報告持有拆分與策略目標缺口，依原工具先在乾淨 SRPP feature 完成 renderer、identity sync 與兩者 check，再納入日報變更並重建最終 runtime、manifest、authority、golden 與 insert-only SQL。兩專案合併推送後登錄、重建必要服務，精確雜湊唯讀回查。不可寫歷史包、補跑報告、手動啟動 producer、寄信或交易。
- [x] 668.5 合成資料驗證兩種 owner 讀取、無登錄、清零、來源或股數不合、待重核、非富邦、重複與缺值、即時及快照回退、成本與庫存隔離、靜態身分及策略／緊急分帳。例富邦現股 200、確認出借 300、國泰 100 股，當期單價 50，策略 500 股 25,000 元、緊急 5,000 元，總值僅增加 15,000 元。真實帳務不可納入 Git。

## 驗證

```bash
bash scripts/spec-check.sh
ruby scripts/tests/docker-external-api-openapi-test.rb
mvn -q -f backend/pom.xml -Dtest='LatestAssets*Test,*Lent*Test,*Srpp*Test,*Decision*Test,*D238*Test' test
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services
# business-services 健康且 BFF 已恢復連線後，再換入同一 V3 身分的 BFF。
docker compose -p asset-management up -d --no-deps --force-recreate bff
docker inspect asset-business-services asset-bff --format '{{.State.Health.Status}}'
curl -fsS http://127.0.0.1:9090/api/assets/latest | python3 -c 'import json,sys;d=json.load(sys.stdin);s=d["snapshot"];v=d["liveAssets"];assert s["id"]==v["snapshotId"];assert all(r["shares"]==r["cashShares"]+r["lentShares"] for r in s["stocks"] if "lentShares" in r)'
```

## 完成報告

LatestAssetsSnapshotService 共用靜態投影，LatestAssetsService 以同列價格及差額更新唯讀即時估值。D238Subaccounts 驗拆分，DecisionInputCaptureAdapter 只在兩個子帳均可核對時扣除國泰緊急市值。未變更資料庫、原始現股及持有人的出借確認。同步 1.33.0 契約與 V3 來源雜湊，BFF 亦須載入更新後的 V3 資源。

離線驗證涵蓋資產與出借 69 項測試、SRPP 兩軌資料與規則驗證，以及 111 組計算與 15 組持有期案例。案例金融輸入及結果不變。正式登錄、服務健康及當輪計算包回讀由合併後的發布收據另行記錄，不回填舊日報。
