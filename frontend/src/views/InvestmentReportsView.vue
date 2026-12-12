<template>
  <section class="investment-reports">
    <header class="report-header">
      <h2>投資報告</h2>
      <div class="date-controls">
        <label for="investment-report-date">報告日期</label>
        <el-date-picker
          id="investment-report-date"
          v-model="reportDate"
          type="date"
          format="YYYY-MM-DD"
          value-format="YYYY-MM-DD"
          :clearable="false"
        />
        <el-button @click="showToday">今天</el-button>
      </div>
    </header>

    <div v-if="state.listStatus === 'loading'" role="status" class="report-status">載入報告中…</div>
    <el-alert v-else-if="state.listStatus === 'error'" title="無法讀取報告清單" type="error" show-icon :closable="false">
      <el-button text type="primary" @click="loader.list(reportDate)">重試</el-button>
    </el-alert>
    <template v-else>
      <div class="session-grid">
        <el-card v-for="session in state.listing.sessions" :key="session.code" shadow="never" class="session-card">
          <template #header><h3>{{ sessionLabel(session.code) }}</h3></template>
          <p v-if="!session.reports.length" class="empty-session">這個日期沒有報告。</p>
          <ul v-else class="report-list">
            <li v-for="report in session.reports" :key="report.id">
              <button
                type="button"
                class="report-choice"
                :aria-pressed="report.id === state.selectedId"
                @click="readReport(report.id)"
              >
                <span class="report-title">{{ report.title }}</span>
                <span class="report-metadata">
                  <span>{{ sourceLabel(report.consumer) }}</span>
                  <span>{{ statusLabel(report.status) }}</span>
                  <time v-if="report.createdAt" :datetime="report.createdAt">存檔 {{ archiveTime(report.createdAt) }}</time>
                </span>
              </button>
            </li>
          </ul>
        </el-card>
      </div>

      <el-card v-if="state.listing.appendices.length" shadow="never" class="historical-appendices">
        <template #header><h3>歷史附錄</h3></template>
        <ul class="report-list">
          <li v-for="{ report, original } in state.listing.appendices" :key="report.id" class="appendix-entry">
            <button
              type="button"
              class="report-choice"
              :aria-pressed="report.id === state.selectedId"
              @click="readReport(report.id)"
            >
              <span class="report-title">{{ report.title }}</span>
              <span class="report-metadata">
                <span>{{ sessionLabel(report.session) }}</span>
                <span>{{ sourceLabel(report.consumer) }}</span>
                <span>{{ statusLabel(report.status) }}</span>
              </span>
            </button>
            <el-button v-if="original" text type="primary" @click="readReport(original.id)">查看正本</el-button>
            <span v-else class="empty-session">未找到原報告</span>
          </li>
        </ul>
      </el-card>
    </template>

    <article v-if="state.selectedId !== null" ref="reader" class="report-reader" tabindex="-1" aria-labelledby="report-reader-title">
      <header class="reader-header">
        <h3 id="report-reader-title">{{ state.detail?.title || '報告正文' }}</h3>
        <el-button text @click="loader.close">關閉</el-button>
      </header>
      <p v-if="state.detailStatus === 'loading'" role="status" class="report-status">載入正文中…</p>
      <el-alert v-else-if="state.detailStatus === 'error'" title="無法讀取報告正文" type="error" show-icon :closable="false">
        <el-button text type="primary" @click="readReport(state.selectedId)">重試</el-button>
      </el-alert>
      <template v-else-if="state.detail">
        <div class="reader-details">
          <span>{{ state.detail.reportDate }}</span>
          <span>{{ sessionLabel(state.detail.session) }}</span>
          <span>{{ sourceLabel(state.detail.consumer) }}</span>
          <span>{{ statusLabel(state.detail.status) }}</span>
          <el-button v-if="reportDocument" text type="primary" @click="showPlainText = !showPlainText">
            {{ showPlainText ? '顯示排版' : '顯示純文字' }}
          </el-button>
        </div>
        <iframe
          v-if="reportDocument && !showPlainText"
          class="report-document"
          :title="state.detail.title"
          :srcdoc="reportDocument"
          sandbox=""
          referrerpolicy="no-referrer"
        ></iframe>
        <pre v-else class="report-text">{{ state.detail.text }}</pre>
      </template>
    </article>
  </section>
</template>

<script setup>
import { bffApi } from '@/api'
import { taipeiDateParts } from '@/utils/tradingCalendarYearWindow.js'
import {
  buildReportDocument,
  createInvestmentReportLoader
} from '@/utils/investmentReports.js'

const SESSION_LABELS = { TW_MORNING: '台股早報', TW_NOON: '台股午報', US: '美股報告' }
const SOURCE_LABELS = { Codex: 'Codex 正式軌', Claude: 'Claude 比較軌', Unknown: '來源不明' }
const STATUS_LABELS = { VERIFIED: '已驗證', INCOMPLETE: '未完成', IMPORTED: '歷史匯入' }
const archiveTimeFormat = new Intl.DateTimeFormat('zh-TW', {
  timeZone: 'Asia/Taipei', dateStyle: 'short', timeStyle: 'short'
})

const reportDate = ref(taipeiDateParts().date)
const showPlainText = ref(false)
const reader = ref(null)
const state = reactive({ listing: null, listStatus: 'loading', selectedId: null, detail: null, detailStatus: 'idle' })
const loader = createInvestmentReportLoader(bffApi.investmentReports, state)
const reportDocument = computed(() => state.detail?.html ? buildReportDocument(state.detail.html) : '')

const sourceLabel = source => SOURCE_LABELS[source] || SOURCE_LABELS.Unknown
const statusLabel = status => STATUS_LABELS[status] || '狀態未提供'
const sessionLabel = session => SESSION_LABELS[session] || '時段未提供'
const archiveTime = value => archiveTimeFormat.format(new Date(value))

watch(reportDate, date => loader.list(date), { immediate: true, flush: 'sync' })
onBeforeUnmount(loader.dispose)

function showToday() {
  const today = taipeiDateParts().date
  if (today === reportDate.value) loader.list(today)
  else reportDate.value = today
}

async function readReport(id) {
  showPlainText.value = false
  loader.open(id)
  await nextTick()
  reader.value?.focus()
}
</script>

<style scoped>
.investment-reports { display: grid; gap: 16px; min-width: 0; }
.report-header, .reader-header, .reader-details, .date-controls { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.report-header, .reader-header { justify-content: space-between; }
.report-header h2, .session-card h3, .historical-appendices h3, .reader-header h3 { margin: 0; }
.session-grid { display: grid; gap: 16px; grid-template-columns: repeat(3, minmax(0, 1fr)); }
.session-card { min-width: 0; }
.report-list { display: grid; gap: 8px; list-style: none; margin: 0; padding: 0; }
.report-choice {
  width: 100%; display: grid; text-align: start; gap: 6px; padding: 10px 12px;
  background: var(--el-bg-color); color: var(--el-text-color-primary); font: inherit;
  border: 1px solid var(--el-border-color-light); border-radius: 6px; cursor: pointer;
}
.report-choice:hover, .report-choice:focus-visible { border-color: var(--el-color-primary); }
.report-choice[aria-pressed="true"] { border-color: var(--el-color-primary); background: var(--el-color-primary-light-9); }
.report-title { font-weight: 600; overflow-wrap: anywhere; }
.report-metadata, .empty-session, .report-status, .reader-details { color: var(--el-text-color-secondary); font-size: 13px; }
.report-metadata { display: flex; flex-wrap: wrap; gap: 4px 10px; }
.empty-session, .report-status { margin: 0; }
.appendix-entry { display: flex; align-items: center; gap: 8px; }
.appendix-entry .report-choice { flex: 1; min-width: 0; }
.report-reader {
  display: grid; gap: 12px; min-width: 0; padding: 16px; scroll-margin-top: 16px;
  background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: 6px;
}
.reader-header h3 { min-width: 0; overflow-wrap: anywhere; }
.report-document { display: block; width: 100%; height: 72vh; border: 1px solid var(--el-border-color-light); background: white; }
.report-text {
  margin: 0; padding: 12px; max-height: 72vh; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere;
  border: 1px solid var(--el-border-color-light); border-radius: 4px;
}
@media (max-width: 1000px) { .session-grid { grid-template-columns: 1fr; } }
</style>
