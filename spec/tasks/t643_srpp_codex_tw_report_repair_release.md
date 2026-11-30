# [t643] Codex 台股日報入口修正的規則包配套發布

**對應 Requirements:** Requirements 187／193（日報計算包與正式規則身分）
**前置任務:** t642
**Liquibase changeset:** 無

## 背景

2026-11-30 Codex 早報在完整讀包前提早結束；午報的長駐 MCP 程序沿用舊版政策驗證器而在資產 L0 前拒絕目前有效規則。SRPP 修正同規則包批次讀取與 MCP 預檢，資產端須發布相同規則包身分；此任務不變動計算公式、投資政策、Swagger、日報時限或交易授權。

## 要做什麼

- [ ] 643.1 凍結 SRPP feature 規則包，逐一驗證 runtime、rules、Codex／Claude daily 和 model simulation。候選 bundle 為 `feb00f111b8278261140519a33d8e5da3a5e26bdee481192c85c85c31548920a`；manifest、model 和 Swagger 分別為 `086fae0dfb57b27e351ed4145c2f876db94b54cb74279c49eb0ed7277e744f7c`、`2d9e2984580c8556ee67417c6f881c186cff17f2f4f11e479d0abcc35a87c845`、`7adbf9ef84058d43b49181f0bdfe6369aff21f42336a3e4b1da16b985e363c0d`。若身分改變須重新凍結及核驗所有相依產物。
- [ ] 643.2 將精確 manifest bytes 複製至資產端，以既有工具產生 insert-only registry SQL 和兩份 golden；model、Swagger、policy document、formula manifest、計算器來源與各 golden 金融輸出均須不變。authority gate、generator、相關測試與離線建置均須通過後才發布。
- [ ] 643.3 先完成規格及架構獨立審查；兩 repo 分別 feature commit、main no-ff merge、push 和遠端 refs 讀回。兩專案完成後從 merged main 受追蹤 SQL 作 insert-only registry 登錄；比對四欄全文與歷史 rows，衝突時停止，不 UPDATE／DELETE。
- [ ] 643.4 用正式 main 設定 rebuild 並 recreate business-services，檢查健康、新 image／container、設定與掛載，逐位元比對 JAR 內 manifest、model、Swagger、SQL；保留其他服務。從 SRPP host 依 Swagger 讀取並完成 9090 唯讀連線驗收。日報正式採用與交付依下一合法排程驗證，不手動啟動報告、producer、寄信或交易。

## 驗證

```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/tw-report-repair-20261130/SRPP --check
python3 scripts/generate-srpp-report-golden.py --srpp-root /Users/steven/.codex/worktrees/tw-report-repair-20261130/SRPP --check
python3 scripts/generate-srpp-long-short-exit-golden.py --srpp-root /Users/steven/.codex/worktrees/tw-report-repair-20261130/SRPP --check
ruby scripts/tests/srpp-report-policy-register-test.rb
ruby scripts/tests/srpp-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest=DecisionPolicyAuthorityTest,SrppReportModuleCalculatorTest,SrppSettingsAuthorityValuesTest,SrppPolicyRegistryServiceTest test
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -DskipTests package
git diff --check
```

## 完成報告

實際驗收、登錄、部署與日報採用狀態記於 `/Users/steven/Project/SRPP/reports/2026-11-30-codex-tw-report-repair/` 收據；健康與連線不等於正式日報採用。
