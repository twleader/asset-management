# [t710] 同步 0050 熊市暫代合併上限 18% 與分批轉回 VOO 規則

**對應 Requirements:** Requirement 210（SRPP 暫時替代政策與資產端權威資料同步）
**前置任務:** t591、t709
**Liquibase changeset:** 無

## 背景

2026-12-25 使用者確認 0050 長期基準和普通上限維持 13%。原 D-220 用普通上限加固定半額限制暫代部位，VOO 缺口大時仍可能超過 18%。美元偏貴且台股熊市期間，僅允許在未投入 VOO 的預算內新增暫代部位，合計最多 18%。美元回落與台股回升可能不同步。

## 要做什麼

- [x] 710.1 獨立審查後才同步 SRPP 候選來源。核對 execution_policy.voo_bridge_d220.combined_cap_0050 為數值 0.18，require_tw_bear_window_0050 為布林 true，0050 普通及豁免上限和目標基準 13%，VOO 基準 21.97%。不把 18% 寫成目標。保留動態準備金投影、2028-06-30 退休及未完成部位最晚 2028-12-31 的安排。
- [x] 710.2 銀行美元即期賣出價大於 32.8 或近兩年即期賣出區間位置至少 90%，TWSE 自近 24 個月最高收盤、各 ETF 自近 52 週完成高點各跌至少 20%。0050 另須當輪 tw_bear_window_active 明確為 true，未知或僅修正窗口不新增。VOO 可直接買優先，未知不推定不可買。保留雷達、資金、價格、證據、原月週限額及去重條件。
- [x] 710.3 核准時只鎖定一次 VOO 未用額度，0050、00881 各半。逐檔原上限加固定半額、可用資金、剩餘本金、共享額度仍取較小值。0050 再限於 0.18 ×（同輪總資產扣本批兩檔費用）減既有占用。占用含核心、短線、暫代、正式預留及同輪承諾，各計一次，不查券商委託。滿額、超額或資格不足的部分留現金，不移給另一檔。月頻模擬用既有熊市訊號與共同股價因子近似，不得冒充日報。
- [x] 710.4 美元賣出價 ≤32.8 且完整兩年位置 <90%，原台股高檔轉弱及分批冷卻條件均過才評估轉出。僅賣具名暫代股數，T+2 確認後 VOO 也要符合原買方條件才分批買進。未合格保留專款，轉出開始後同批不再新建，截止或被動超限不強賣。
- [x] 710.5 核准後同步 backend 的 model_inputs、policy_manifest、正式政策文件、相關 golden、insert-only 登錄 SQL 和 srpp-simulator/runtime。校驗公式來源與規則包身分。保持原 BLOCKED、零量、未知狀態，不新增正式暫代執行量、API、交易、發信、排程、DB schema 或券商動作。

## 驗證

先驗證規格及 SRPP 的離線計算。SRPP_FEATURE 指向同批 SRPP 受管工作區。

```sh
bash scripts/spec-check.sh
(cd "$SRPP_FEATURE" && python3 scripts/test_voo_bridge.py && python3 scripts/policy_bundle.py rules)
```

確認門檻等號、非熊市、預留、同批費用、超額、00881 不挪額、歸屬及分批交割。以下為獨立審查及正式變更核准後的驗證，須先取得兩案發布與部署條件，避免連帶啟動其他維護。

```sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$SRPP_FEATURE" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$SRPP_FEATURE" --check
python3 "$SRPP_FEATURE/scripts/export_settings_runtime.py" --destination "$PWD/srpp-simulator/runtime" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -f pom.xml -pl backend -am test
docker compose -p asset-management build business-services srpp-simulator
docker compose -p asset-management up -d --no-deps --force-recreate business-services srpp-simulator
docker compose -p asset-management ps business-services srpp-simulator
```

正式發布須比對新 bundle、registry、實際 JAR 及 simulator 來源，並另列合法時窗內的 9090 採用結果。服務健康不證明正式計算包已採用。

## 完成報告

獨立審查檢查了資產端三份規格及 SRPP 十四個候選檔案，第一輪通過。已同步模型、規則包、登錄 SQL 與模擬來源。正式目標文件、V3 公式及薪資來源未變。規則包為 `b3d6de1dfdb4d7c863db0e2f5f66b3e9283420e0bf82379d5e3e0b11a0857656`。

SRPP 暫代測試 25 項及 1,536 組合成容量檢查通過。相同離線輸入下的擴大回歸，基底 293 項、候選 302 項各有相同的 3 項失敗和 12 項錯誤。保留 D-222 及正式 API 的既有限制。發布階段的主線、登錄、容器、查詢結果和正式日報採用狀態另列於 SRPP 的 `reports/bridge18-20261226/`。
