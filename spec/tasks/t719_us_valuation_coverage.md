# [t719] 美股殖利率無法驗證時不列入估值完整度

**對應 Requirements:** Requirement 74（美股個股的本益比、股價淨值比與殖利率歷史分位要能用於交易雷達的估值判斷）
**前置任務:** 無
**Liquibase changeset:** 無

## 背景

交易雷達的 1～6 月買進、加碼與試單候選，要求個股的估值群組完整度至少 70%。估值群組有本益比 `pe`、股價淨值比 `pb`、殖利率 `dividend_yield` 三個分量，權重各三分之一，`MISSING` 留在分母，`NOT_APPLICABLE` 退出分母。

2026-12-29 實測，美股個股的 `dividend_yield` 全數為 `MISSING`。推導殖利率因缺少股利與歷史股價同基準的證明，自 2026-11-05 起一律為空，Yahoo 觀測值最多 133 筆，未達 250 筆，AMZN 與 AMD 則沒有配息。完整度最高只有 66.7%，所以美股個股的 1～6 月候選全部被降級，當日 NVDA 由 `ADD_CANDIDATE` 降為 `HOLD`。正確行為是殖利率無法驗證時退出分母，只以本益比與股價淨值比判斷。

## 要做什麼

- [x] 719.1 修改 `backend/src/main/java/com/steven/assets/service/TradingRadarEvidenceConfidenceResolver.java` 的 `valuationGroup`。群組適用（股票類別且商品為個股）、`in.market()` 為「美股」且 `dividend_yield` 分量為 `Applicability.MISSING` 時，改建為 `Applicability.NOT_APPLICABLE`。名稱與權重（三分之一）不變，`asOfDate` 與 `provider` 為 null，`missingReason` 為「美股殖利率尚無可驗證的 250 筆正值歷史，不列入估值完整度」。`AVAILABLE` 與 `STALE` 原樣保留。
- [x] 719.2 群組維持 `participates=true`，三個分量的順序維持 `pe`、`pb`、`dividend_yield`。`pe`、`pb` 的判定不得改動。
- [x] 719.3 不得修改 `weightedCoverage`、70% 門檻、250 筆門檻、群組權重、`TradingRadarEvidenceGate`、`FundamentalAnalysisService`、`TradingRadarRuleEngine`、`external-materials-service`、美元匯率偏好與除息後 15 日退避。`RULE_VERSION` 維持 `TW_RULES_V28`，`ACTION_POLICY_VERSION` 維持 `EVIDENCE_GATE_V2`，因為台股報告擷取 `SrppReportExtraCaptureAdapter` 精確比對 `TW_RULES_V28` 與 `EVIDENCE_GATE_V2`，其他消費端另有允許清單，升版須另案跨專案發布。
- [x] 719.4 不改 API 欄位、OpenAPI、資料表、排程與前端。不得新增任何下單功能。
- [x] 719.5 在 `TradingRadarEvidenceConfidenceResolverTest` 補測試，美股個股涵蓋：`pe`、`pb` 可用而殖利率缺漏時，完整度為 1.0、`dividend_yield` 為 `NOT_APPLICABLE` 且原因文字相符、群組仍參與；只有 `pe` 可用時為 0.5 且 `meets(MEDIUM, .70)` 為 false；`fundamental` 為 null 時為 0；三項皆可用時殖利率為 `AVAILABLE`、完整度 1.0；殖利率有日期但已過期時為 `STALE`、完整度三分之二。另驗台股個股只缺殖利率時仍為 `MISSING`、完整度三分之二。
- [x] 719.6 在 `TradingRadarEvidenceGateTest` 補端到端測試，經真實 resolver 產生證據後呼叫 `TradingRadarEvidenceGate.apply`。美股個股在其他必要群組完整時，`pe`、`pb` 可用而殖利率缺漏的 `ADD_CANDIDATE` 維持不變，缺 `pb` 時降為 `HOLD`。

## 驗證

```bash
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am test -DextraArgLine=-Dnet.bytebuddy.experimental=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest='TradingRadar*Test,BacktestServiceTest,FundamentalAnalysisServiceTest'
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f pom.xml -pl backend -am test -DextraArgLine=-Dnet.bytebuddy.experimental=true
docker compose -p asset-management build --no-cache business-services
docker compose -p asset-management up -d --no-deps --force-recreate business-services
curl -s 'http://127.0.0.1:9090/api/public/trading-radar/stock?stockCode=NVDA&market=%E7%BE%8E%E8%82%A1' | python3 -c "import json,sys; s=json.load(sys.stdin)['stock']; print(s['candidateAction'], s['action'], s['evidence']['evidenceGroups']['VALUATION'])"
```

部署後核對 NVDA、MSFT、GOOGL、AMZN、AMD 的估值完整度為 1.0，ASML、MRVL、COIN 仍低於 0.7，台股個股的估值分量與部署前相同。候選動作隨行情變動，不以特定動作作為驗收條件。

## 完成報告

2026-12-29 完成。正式程式只改 `TradingRadarEvidenceConfidenceResolver.valuationGroup`，另補 9 個測試（比規格多 1 個，涵蓋殖利率有日期但歷史不足）。完整後端測試 4,576 個，零失敗、零錯誤、10 個略過。Codex 規格審查第二輪與架構審查第一輪皆為 PASS。

已重建 `business-services` 並經 9090 核對。NVDA、MSFT、GOOGL、AMZN、AMD 估值完整度由 66.7% 變為 100%，ASML、MRVL、COIN 維持 0%，22 檔台股與部署前相同。NVDA 的 1～6 月動作由續抱變為加碼候選。其餘美股仍受匯率、除息退避或資料不足限制，結果不變。
