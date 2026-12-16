# [t676] 美股日報凍結前補證與備援原文

**對應 Requirements:** Requirement 199（美股凍結前補證）
**前置任務:** t675
**Liquibase changeset:** 無

## 背景

2026 年 12 月 16 日美股日報初次預檢後即設定資料截止，發行人原文稍後才取得。備援收據未進入既有閱讀工具，可比報價亦有未採用項目。

## 要做什麼

- [ ] 676.1 SRPP 逐檔分開列出原文收據、備援閱讀、比價採用及技術資料缺口，凍結前明示待補項目。核對同輪時間、來源身分、原件 SHA-256 與路徑。晚到、缺損、未讀、未採用都不可轉為交易許可。以原件及異常案例驗證，保留局部降級及未完成歸檔，不改寫歷史。
- [ ] 676.2 以既有工具同步受控規則、必要鏡像及 golden、insert-only SQL，不調整模型、交易規則、資產業務邏輯、Swagger 或排程。兩案測試、提交、no-ff 合併、推送並核對遠端，登錄後立即以同雜湊查 9090 美股業務 API，乾淨 main 重建及 recreate business-services、bff，再驗 JAR、連線及同雜湊讀回。超出時窗的阻擋據實保留，禁止重跑、寄信與交易。

## 驗證

只在兩案落地及登錄核對後部署。自然採用另驗。
```sh
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root /Users/steven/.codex/worktrees/us-audit-1216/SRPP --check
python3 scripts/tests/srpp-formula-v3-test.py
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -q -f backend/pom.xml -Dtest='*UsReport*Test,DecisionPolicyAuthorityTest' test
cd /Users/steven/Project/asset-management-main
docker compose -p asset-management build business-services bff
docker compose -p asset-management up -d --no-deps --force-recreate business-services bff
```

## 完成報告

於 SRPP reports/us-audit-1216/summary.md 記錄逐檔原件重播、驗證、兩案提交與部署結果，列明仍待自然排程驗收的項目。
