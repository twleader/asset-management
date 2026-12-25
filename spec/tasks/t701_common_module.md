# [t701] 新建共用模組並合併累計轉單季公式

**對應 Requirements:** 195（基本面估值）、225（架構符規）
**前置任務:** t700
**Liquibase changeset:** 無

## 背景

`FundamentalAnalysisService.standaloneValue` 與 `UsValuationDerivationService.standaloneValue` 是同一公式的兩份實作，只靠測試比對維持一致。使用者決定新建共用模組。

## 要做什麼

- [x] 701.1 新增 `common/pom.xml`，座標 `com.steven:asset-common:1.0.0`、packaging jar、Java 25、無執行期依賴，測試用 JUnit Jupiter，版本沿用 Spring Boot 4.1.1 管理的版本。
- [x] 701.2 新增 `common/src/main/java/com/steven/assets/common/finance/StandaloneQuarter.java`，方法 `static BigDecimal value(int quarter, BigDecimal cumulative, BigDecimal previousCumulative)`，語意如下：累計值為 null 回 null。第 1 季直接回累計值並忽略前季。季別不在 1–4 或前季為 null 回 null。其餘回累計減前季，不四捨五入。
- [x] 701.3 backend 與 external-materials-service 加入此依賴，兩份 `standaloneValue` 刪除，呼叫端改用共用方法。兩邊原有的斷言移到共用模組測試，兩服務保留各自的端到端計算測試。
- [x] 701.4 根目錄新增聚合 `pom.xml`（packaging pom，座標 `com.steven:asset-parent-aggregator:1.0.0`），modules 為 `common`、`backend`、`external-materials-service`、`bff`。不改各服務的 parent 與座標。bff 不依賴 common。
- [x] 701.5 `docker-compose.yml` 的 business-services 與 external-materials-service 加入 `additional_contexts: common: ./common`。兩份 Dockerfile 在 `dependency:go-offline` 前複製 common 的 `pom.xml` 與 `src` 並安裝到映像內的本機倉庫，不複製 `target`。執行階段映像不變。
- [x] 701.6 本機建置改用 `mvn -f pom.xml -pl <服務> -am`。若要用 `-f <服務>/pom.xml` 單獨建置，須先安裝 common。common 的內容或介面變更時必須提高版本號，因為所有 worktree 共用 `~/.m2`。此規則寫入 `CLAUDE.md` 的服務啟動段、`spec/steering/tech.md` 與 `spec/steering/structure.md`。
- [x] 701.7 逐一更新仍會在 repo 內執行的腳本與啟動檔（`start.sh`、`scripts/**`、`.claude/skills/**`、`.agents/skills/**`），使其在 `~/.m2` 沒有 common 時也能建置。歷史任務檔不改。`.gitignore` 加入 `common/target/`。

## 驗證

```bash
M=/usr/local/apache-maven/apache-maven-3.9.11/bin/mvn
$M -o -f pom.xml -pl common,backend,external-materials-service -am test
grep -rna "standaloneValue" backend/src/main external-materials-service/src/main   # 應無輸出
docker compose -p asset-management build --no-cache business-services external-materials-service
```

## 完成報告

2026-12-25 完成 701.1–701.7。

- 兩份 `standaloneValue` 已刪除，兩服務改用 `StandaloneQuarter.value`。
- `scripts/**` 沒有呼叫 Maven 的腳本，不需修改。`start.sh` 另移除早已失效的「匯入 Excel」提示。
- SDD 閘門與 commit hook 尚未涵蓋 `common/**`，本次未改。
