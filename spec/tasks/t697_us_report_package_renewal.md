# [t697] 美股計算包比價前換新與報告續行

**對應 Requirements:** 199（美股報告）
**前置任務:** t696
**Liquibase changeset:** 無

## 背景

12 月 22 日與 23 日的計算包在凍結時分別為約 301 秒，剛超過 300 秒上限而整包拒絕。資料庫紀錄顯示這兩日窗口內每分鐘都有新包，SRPP 規格卻禁止重取。12 月 17 日則因檢查順序偏差而結束整輪。t696 縮短比價到凍結的延誤，未處理首包老化。

## 要做什麼

- [ ] 697.1 SRPP 的 scripts/us_report_window.py 在 pair-and-freeze 比價前至多換新一次，條件如下。
  - 觸發：最早到期來源剩餘不足 180 秒，或首包僅因過期、HTTP 202、429、5xx、連線或逾時錯誤、取包中斷而不可用。只看時效與傳輸狀態，不看計算結果。409 等其他 4xx、內容矛盾與未來時間不換。既有 DIRECT_ASSETS_STALE 同時代表過期與未來時間，須以直接資產原件的 generatedAt 對照該次查詢完成時刻，確認不在未來才換，原錯誤碼與驗證器不改。
  - 取得：以同一帳戶與請求身分重新取直接資產及計算包，整段上限 75 秒，並受原查詢截止約束。凍結後不得換新。
  - 採用：新包完整通過原獨立驗證，且美股持股股數與首包相同。300 秒時效不變。服務來源未變時會回傳同一包，仍按包內原始擷取時間驗證，過期即不採用。
  - 未採用：還原首包並記錄具名原因，照常凍結。首包採用新包後移入 superseded-calculation，未採用的新件留在 rejected-renewal，兩者都不刪除。
  - 阻擋：首包已驗證阻擋而新包未列的交易腿列入 keepBlocked，本輪維持阻擋。
  - 中斷：換新途中程序終止時，下一次執行先在本機還原首包，不再外查。其他取數段留下空標記時列入 interruptedStages，後續段落與凍結照常執行。
  - 測試逐項涵蓋採用、首包仍新鮮時不重取、持股改變、409、同一過期包、直接資產 generatedAt 在未來、程序終止與部分搬移復原、不可換新的原因、維持阻擋及中斷段。
- [ ] 697.2 更新 SRPP 的 AGENTS.md、docs/US_REPORT_EVIDENCE.md 與 docs/DATA_FETCH_RULES.md，寫明 697.1 的條件與下列規則，再用既有工具重建執行契約與規則包。
  - 續行：開始時刻、交易日、規則檢查與直接資產核對通過後，步驟順序偏差、漏確認、單段中斷或單一來源失敗須補做或降級後續行，並產出歸檔報告。
  - 標題「未完成」只用於三種情形：聯集或逐檔結論不全、凍結時正式計算包仍無法採用致共同交易判定不可用（含不可換新或未換新的拒絕、換新失敗且首包不可用、新包未通過凍結複驗）、必讀或正文核對未完成。換新失敗但首包通過凍結複驗者不算。其餘缺口在正文具名。
  - 必要證據不足的交易腿不得給可執行價位或數量。
- [ ] 697.3 資產端同步 backend/src/main/resources/srpp/decision/policy_manifest.json、backend/src/main/resources/srpp/report/d201-registration.sql，以及 backend/src/test/resources/srpp 下的 report-same-input-golden.json 與 report-long-short-exit-golden.json。模型、正式政策文件、V3、Swagger 與金融案例不變。
- [ ] 697.4 測試、離線建置與獨立審查通過後，兩專案各自 commit、no-ff 合併、推送並核對遠端。再以新增方式登錄，從乾淨 main 重建及重新建立 business-services，核對設定、健康、JAR、一般 9090 及兩軌精確雜湊。窗外查詢只作診斷。禁止手動啟動 producer、重跑報告、改寫歷史、寄信或交易。

## 驗證

```sh
S=/Users/steven/Project/SRPP/.claude/worktrees/great-brattain-b50067
export SRPP_RELEASE_WORKTREE="$S"
(cd "$S/scripts" && python3 test_us_report_window.py)
bash scripts/spec-check.sh
python3 scripts/check-srpp-report-authority.py --srpp-root "$S" --check
python3 scripts/generate-srpp-formula-v3.py --srpp-root "$S" --check
ruby scripts/tests/srpp-report-policy-register-test.rb
/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn -o -f backend/pom.xml -Dtest='*SrppReport*Test,DecisionPolicyAuthorityTest,UsReport*Test' package
```

真實資料離線重播：以 12 月 23 日原件及資料庫中 22:44:02 發布的包，在原凍結時刻 22:45:01.267 換新後獨立驗證須通過，逐檔過期報價仍須標出。
