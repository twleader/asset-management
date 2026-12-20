<template>
  <div class="exchange-rate-page">
    <el-card class="pair-selector-card">
      <div class="pair-controls">
        <div class="currency-field">
          <label for="exchange-rate-base">基準幣</label>
          <el-select id="exchange-rate-base" v-model="baseCurrency" aria-label="基準幣" class="currency-select">
            <el-option
              v-for="currency in currencies"
              :key="currency.code"
              :label="currency.label"
              :value="currency.code"
              :disabled="currency.code === quoteCurrency" />
          </el-select>
        </div>
        <el-button
          class="pair-swap-button"
          circle
          plain
          aria-label="互換基準幣與報價幣"
          title="互換基準幣與報價幣"
          @click="swapCurrencies">
          ⇄
        </el-button>
        <div class="currency-field">
          <label for="exchange-rate-quote">報價幣</label>
          <el-select id="exchange-rate-quote" v-model="quoteCurrency" aria-label="報價幣" class="currency-select">
            <el-option
              v-for="currency in currencies"
              :key="currency.code"
              :label="currency.label"
              :value="currency.code"
              :disabled="currency.code === baseCurrency" />
          </el-select>
        </div>
        <div class="equivalence-panel">
          <template v-if="queryStatus === 'ready' && latestRate">
            <div class="equivalence-main" :title="formatRateFull(latestRate.midRate)">
              <span>1 {{ baseCurrency }}</span>
              <span class="equivalence-equals">=</span>
              <strong>{{ formatRate(latestRate.midRate) }}</strong>
              <span>{{ quoteCurrency }}</span>
            </div>
            <div class="equivalence-meta">
              <el-tag size="small" effect="plain">{{ basisLabel }}</el-tag>
              <span>{{ latestRate.rateDate }}</span>
              <span v-if="pairResult.derived" class="reference-note">依同日台幣牌價換算，僅供參考</span>
            </div>
          </template>
          <span v-else-if="queryStatus === 'loading'" class="equivalence-placeholder">載入所選牌告資料…</span>
          <span v-else-if="queryStatus === 'error'" class="equivalence-error">查詢失敗，請重試</span>
          <span v-else class="equivalence-placeholder">所選期間沒有成對牌告資料</span>
        </div>
      </div>
    </el-card>

    <div class="kpi-grid">
      <el-card class="kpi-card">
        <div class="kpi-label">最新中間價</div>
        <div class="kpi-value" :title="latestRate ? formatRateFull(latestRate.midRate) : ''">{{ latestRate ? formatRate(latestRate.midRate) : '—' }}</div>
        <div class="kpi-sub">{{ pairTitle }}</div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-label">{{ buyRateLabel }}</div>
        <div class="kpi-value buy-value" :title="latestRate ? formatRateFull(latestRate.buyRate) : ''">{{ latestRate ? formatRate(latestRate.buyRate) : '—' }}</div>
        <div class="kpi-sub">{{ unitLabel }}</div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-label">{{ sellRateLabel }}</div>
        <div class="kpi-value sell-value" :title="latestRate ? formatRateFull(latestRate.sellRate) : ''">{{ latestRate ? formatRate(latestRate.sellRate) : '—' }}</div>
        <div class="kpi-sub">{{ unitLabel }}</div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-label">資料筆數</div>
        <div class="kpi-value">{{ rateData.length.toLocaleString() }}</div>
        <div class="kpi-sub" v-if="rateData.length">{{ rateData[0].rateDate }} 至 {{ latestRate?.rateDate }}</div>
        <div class="kpi-sub" v-else>目前所選期間</div>
      </el-card>
    </div>

    <el-card class="chart-card">
      <template #header>
        <div class="chart-card-header">
          <div>
            <span class="section-title">歷史匯率走勢</span>
            <span class="chart-pair-label">{{ pairTitle }}</span>
          </div>
          <div class="chart-actions">
            <el-button-group class="range-buttons">
              <el-button
                v-for="option in rangeOptions"
                :key="option.months"
                size="small"
                :type="selectedMonths === option.months ? 'primary' : ''"
                @click="selectedMonths = option.months">{{ option.label }}</el-button>
            </el-button-group>
            <el-button
              size="small"
              :loading="backfilling"
              :disabled="queryStatus === 'loading' || backfilling"
              title="回補所選外幣近十年的牌價"
              @click="onBackfill">回補資料</el-button>
            <el-button
              size="small"
              type="primary"
              :disabled="queryStatus !== 'ready' || rateData.length === 0 || exporting"
              @click="openExport">手動匯出 Excel</el-button>
          </div>
        </div>
      </template>
      <el-skeleton v-if="queryStatus === 'loading'" :rows="7" animated />
      <el-alert v-else-if="queryStatus === 'error'" type="error" :closable="false" show-icon :title="queryError">
        <template #default><el-button link type="primary" @click="fetchData">重試查詢</el-button></template>
      </el-alert>
      <el-empty v-else-if="queryStatus === 'empty'" description="所選期間沒有可用的成對牌告資料。" :image-size="90" />
      <v-chart v-else-if="queryStatus === 'ready'" :key="queryIdentity" :option="mainChartOption" style="height:390px" autoresize />
    </el-card>

    <div class="analysis-grid">
      <el-card>
        <template #header><span class="section-title">區間統計 · 中間價</span></template>
        <el-skeleton v-if="queryStatus === 'loading'" :rows="3" animated />
        <el-alert v-else-if="queryStatus === 'error'" type="error" :closable="false" :title="queryError" />
        <el-empty v-else-if="queryStatus === 'empty'" description="沒有可統計的資料" :image-size="70" />
        <el-descriptions v-else :column="2" border size="small">
          <el-descriptions-item label="最高">{{ formatRate(stats?.max) }}</el-descriptions-item>
          <el-descriptions-item label="最高日期">{{ stats?.maxDate || '—' }}</el-descriptions-item>
          <el-descriptions-item label="最低">{{ formatRate(stats?.min) }}</el-descriptions-item>
          <el-descriptions-item label="最低日期">{{ stats?.minDate || '—' }}</el-descriptions-item>
          <el-descriptions-item label="平均">{{ formatRate(stats?.avg) }}</el-descriptions-item>
          <el-descriptions-item label="波動幅度">{{ formatRate(stats?.range) }}</el-descriptions-item>
        </el-descriptions>
      </el-card>
      <el-card>
        <template #header><span class="section-title">買入／賣出價差走勢</span></template>
        <el-skeleton v-if="queryStatus === 'loading'" :rows="3" animated />
        <el-alert v-else-if="queryStatus === 'error'" type="error" :closable="false" :title="queryError" />
        <el-empty v-else-if="queryStatus === 'empty'" description="沒有可顯示的價差資料" :image-size="70" />
        <v-chart v-else :key="`${queryIdentity}-spread`" :option="spreadChartOption" style="height:250px" autoresize />
      </el-card>
    </div>

    <!-- 獨立排程匯出設定（Task 512） -->
    <el-card>
      <template #header>
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span class="section-title">⏱️ 固定 USD/TWD 自動匯出排程</span>
          <el-button size="small" type="primary" :disabled="scheduleLoading || scheduleMutationBusy || !!scheduleLoadError || schedules.length >= MAX_EXPORT_SCHEDULES" @click="openNewSchedule">新增排程</el-button>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        show-icon
        class="schedule-pair-note"
        title="排程匯出固定為 USD/TWD，與上方雙幣歷史查詢及手動 Excel 匯出分開設定。立即匯出會依該筆已儲存的排程執行。" />

      <el-alert v-if="scheduleLoadError" type="error" :closable="false" show-icon style="margin-bottom:12px" :title="scheduleLoadError">
        <template #default><el-button link type="primary" @click="loadSchedules">重試載入</el-button></template>
      </el-alert>
      <el-skeleton v-if="scheduleLoading" :rows="2" animated />
      <el-empty v-else-if="!scheduleLoadError && schedules.length === 0" description="尚未建立排程，按右上「新增排程」開始。" :image-size="80" />

      <div v-for="(item, index) in schedules" :key="item.id" class="schedule-row">
        <div class="schedule-row-head">
          <div style="display:flex;align-items:center;gap:8px">
            <strong>{{ item.name || `排程 #${index + 1}` }}</strong>
            <el-tag size="small" :type="item.enabled ? 'success' : 'info'">{{ item.enabled ? '啟用' : '停用' }}</el-tag>
          </div>
          <div style="display:flex;gap:8px">
            <el-button size="small" :loading="scheduleMutationBusy && activeScheduleId === item.id && activeScheduleAction === 'run'" :disabled="scheduleLoading || scheduleMutationBusy || !!scheduleLoadError" @click="handleRunNow(item)">立即匯出</el-button>
            <el-button size="small" type="primary" :disabled="scheduleLoading || scheduleMutationBusy || !!scheduleLoadError" @click="openEditSchedule(item)">編輯設定</el-button>
            <el-popconfirm title="確定刪除這筆排程？" width="200" @confirm="handleDeleteSchedule(item)">
              <template #reference><el-button size="small" type="danger" :disabled="scheduleLoading || scheduleMutationBusy || !!scheduleLoadError">刪除</el-button></template>
            </el-popconfirm>
          </div>
        </div>
        <div>每日 {{ formatExportScheduleTime(item.runHour, item.runMinute) }}；{{ formatExportRangeMonths(item.rangeMonths) }}；本機資料夾 {{ item.outputSubpath || '家目錄根' }}</div>
        <div class="schedule-status">上次執行：{{ item.lastRunAt || '—' }}　{{ item.lastRunStatus || '' }}</div>
        <div v-if="auth.isConfiguredAdmin" class="schedule-status">
          Google Drive：{{ item.gdriveEnabled ? '已啟用' : '停用' }}；{{ item.gdriveSubpath || '未選資料夾' }}；上次上傳 {{ item.gdriveLastRunAt || '—' }}　{{ item.gdriveLastStatus || '' }}
        </div>
      </div>

      <el-dialog v-model="scheduleDialog.visible" :title="scheduleDialog.mode === 'create' ? '新增匯率匯出排程' : '編輯匯率匯出排程'" width="680px" :close-on-click-modal="!scheduleMutationBusy" :close-on-press-escape="!scheduleMutationBusy" :show-close="!scheduleMutationBusy" :before-close="closeScheduleDialog">
        <el-form v-if="scheduleDialog.draft" :disabled="scheduleMutationBusy" :inline="true" label-width="100px" class="schedule-form">
          <el-form-item label="名稱"><el-input v-model="scheduleDialog.draft.name" maxlength="20" show-word-limit style="width:220px" placeholder="（選填，會進檔名）" /></el-form-item>
          <el-form-item label="啟用每日排程"><el-switch v-model="scheduleDialog.draft.enabled" /></el-form-item>
          <el-form-item label="每日執行時間"><el-time-picker v-model="scheduleDialog.draft._time" format="HH:mm" value-format="HH:mm" placeholder="時:分" style="width:130px" /></el-form-item>
          <el-form-item label="匯出範圍">
            <el-select v-model="scheduleDialog.draft.rangeMonths" style="width:170px">
              <el-option v-for="option in getExportRangeMonthOptions(scheduleDialog.draft.rangeMonths)" :key="String(option.value)" :label="option.label" :value="option.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="輸出資料夾">
            <el-input v-model="scheduleDialog.draft.outputSubpath" readonly placeholder="（家目錄根）" style="width:240px">
              <template #append><el-button :disabled="scheduleMutationBusy" @click="openDirPicker('local')">選擇</el-button></template>
            </el-input>
          </el-form-item>
          <el-form-item v-if="auth.isConfiguredAdmin" label="同步 Google Drive">
            <div style="display:flex;flex-direction:column;gap:6px">
              <div style="display:flex;align-items:center;gap:12px">
                <el-switch v-model="scheduleDialog.draft.gdriveEnabled" />
                <el-input v-model="scheduleDialog.draft.gdriveSubpath" readonly placeholder="（尚未選擇 Drive 資料夾）" :disabled="scheduleMutationBusy || !scheduleDialog.draft.gdriveEnabled" style="width:260px">
                  <template #append><el-button :disabled="scheduleMutationBusy || !scheduleDialog.draft.gdriveEnabled" @click="openDirPicker('gdrive')">選擇</el-button></template>
                </el-input>
              </div>
              <div style="font-size:12px;color:var(--el-text-color-secondary);line-height:1.7">
                {{ driveSyncHint }}
                <template v-if="scheduleDialog.draft.gdriveEnabled && scheduleDialog.draft.gdriveSubpath"><br />Drive 落點：<code>{{ scheduleDialog.draft.gdriveRemote || 'GDriveOutput' }}:{{ scheduleDialog.draft.gdriveSubpath }}</code></template>
                <br />上次上傳：{{ scheduleDialog.draft.gdriveLastRunAt || '—' }}　{{ scheduleDialog.draft.gdriveLastStatus || '' }}
              </div>
            </div>
          </el-form-item>
        </el-form>
        <div class="schedule-hint">
          以主機家目錄 <code>{{ baseDir || '/home/steven' }}</code> 為根。每筆排程於自己的時間匯出所選匯率範圍，產生
          <code>台幣兌美元_{使用者ID}[_{名稱}]_YYYYMMDD.xlsx</code> 與同名 <code>.json</code>。
          同一使用者、日期、資料夾與名稱會覆寫；請以不同名稱或資料夾保留多份。空白名稱沿用舊檔名；取消會丟棄草稿。
        </div>
        <div class="schedule-status">上次執行：{{ scheduleDialog.draft?.lastRunAt || '—' }}　{{ scheduleDialog.draft?.lastRunStatus || '' }}</div>
        <template #footer><el-button :disabled="scheduleMutationBusy" @click="cancelScheduleDialog">取消</el-button><el-button type="primary" :loading="scheduleMutationBusy && activeScheduleAction === 'save'" :disabled="scheduleMutationBusy" @click="saveSchedule">儲存排程</el-button></template>
      </el-dialog>

      <div class="schedule-hint" style="margin-top:10px">本機輸出根目錄：<code>{{ baseDir || '/home/steven' }}</code>。立即匯出使用該筆已儲存的設定。</div>
    </el-card>

    <!-- 輸出資料夾選擇器 -->
    <el-dialog v-model="dirPicker.visible" :title="dirPickerTitle" width="560px">
      <div class="dir-picker-path">
        目前選擇：<code>{{ dirPickerPreview }}</code>
      </div>
      <!-- Drive 端讀取失敗必須顯示原因；空樹會被誤讀為「Drive 裡沒有資料夾」而以為選錯位置 -->
      <el-alert
        v-if="dirPicker.error"
        type="error"
        :closable="false"
        show-icon
        style="margin-bottom:12px"
        :title="dirPicker.error"
      />
      <el-tree
        :key="dirPicker.treeKey"
        lazy
        :load="loadDirNode"
        :props="dirTreeProps"
        node-key="key"
        highlight-current
        :expand-on-click-node="false"
        :default-expanded-keys="['__root__']"
        class="dir-tree"
        @node-click="onDirNodeClick" />
      <div class="dir-new-sub">
        <span class="dns-label">新增子資料夾</span>
        <el-input v-model="dirPicker.newSub" placeholder="（選填）在所選資料夾下新增，寫檔時自動建立"
          style="width:340px" clearable />
      </div>
      <template #footer>
        <el-button @click="dirPicker.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmDirPick">確定</el-button>
      </template>
    </el-dialog>

    <!-- 匯出對話框：指定時間區間，存檔位置由瀏覽器另存對話框決定 -->
    <el-dialog v-model="exportDialog.visible" :title="`匯出 ${pairTitle} 匯率`" width="min(480px, 94vw)">
      <el-form label-width="90px">
        <el-form-item label="時間區間">
          <el-date-picker
            v-model="exportDialog.range"
            type="daterange"
            value-format="YYYY-MM-DD"
            start-placeholder="起始日"
            end-placeholder="結束日"
            :clearable="false"
            style="width:100%"
          />
        </el-form-item>
        <el-form-item label="輸出內容">
          <div class="dialog-note">
            <b>日期、買入價、賣出價、中間價、價差</b>，按日期由早到晚排列。
            每 1 {{ baseCurrency }} 折合 {{ quoteCurrency }}，略過缺少牌價的日期。
          </div>
        </el-form-item>
        <el-form-item label="存檔位置">
          <div class="dialog-note">
            <template v-if="canPickDirectory">
              按下匯出後會開啟系統「另存新檔」對話框，可自行選擇資料夾與檔名。
            </template>
            <template v-else>
              目前瀏覽器不支援選擇資料夾，檔案將存到瀏覽器預設下載資料夾。
            </template>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="exportDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="exporting" @click="onExport">匯出</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import { TitleComponent, TooltipComponent, LegendComponent, GridComponent, DataZoomComponent, MarkLineComponent, MarkPointComponent } from 'echarts/components'
import VChart from 'vue-echarts'
import { bffApi, apiErrorMessage } from '@/api'
import { showGdriveSelfCheckWarning } from '@/utils/gdriveSelfCheck'
import { driveSyncHint, showDualExportResult } from '@/utils/dualExportMessage'
import { useAuthStore } from '@/stores/authStore'
import {
  EXCHANGE_RATE_CURRENCIES,
  EXCHANGE_RATE_MONTH_OPTIONS,
  createRequestGeneration,
  currencyLabel,
  formatPairRate,
  pairTitle as buildPairTitle
} from '@/utils/exchangeRatePair'
import {
  MAX_EXPORT_SCHEDULES,
  buildExportSchedulePayload,
  createExportScheduleDraft,
  formatExportScheduleTime,
  formatExportRangeMonths,
  getExportRangeMonthOptions,
  getExportScheduleError,
  requireExportScheduleList
} from '@/utils/exportSchedules'
import { ElMessage } from 'element-plus'

use([CanvasRenderer, LineChart, TitleComponent, TooltipComponent, LegendComponent, GridComponent, DataZoomComponent, MarkLineComponent, MarkPointComponent])

const currencies = EXCHANGE_RATE_CURRENCIES
const rangeOptions = EXCHANGE_RATE_MONTH_OPTIONS
const baseCurrency = ref('USD')
const quoteCurrency = ref('TWD')
const rateData = ref([])
const pairResult = ref(null)
const backfilling = ref(false)
const selectedMonths = ref(120)
const queryStatus = ref('loading')
const queryError = ref('')
const requestGeneration = createRequestGeneration()
let queryController = null

const exporting = ref(false)
const exportDialog = reactive({ visible: false, range: [] })

// File System Access API：可讓使用者自選存檔目錄；Safari／舊版瀏覽器沒有，退回一般下載
const canPickDirectory = typeof window !== 'undefined' && 'showSaveFilePicker' in window

// 每列是一筆獨立排程；所有 mutation 共用單一 busy guard。
const schedules = ref([])
const baseDir = ref('')
const gdriveRemote = ref('')
const scheduleLoading = ref(true)
const scheduleLoadInFlight = ref(false)
const scheduleLoadError = ref('')
const scheduleMutationBusy = ref(false)
const activeScheduleId = ref(null)
const activeScheduleAction = ref('')
const scheduleDialog = reactive({ visible: false, mode: 'create', draft: null })

// 輸出資料夾選擇器（檔案總管式樹狀）
// mode：'local'＝本機家目錄樹、'gdrive'＝Drive remote 樹（回傳形狀相同，共用同一棵 el-tree）
const dirPicker = reactive({
  visible: false, mode: 'local', baseDir: '', picked: '', newSub: '', treeKey: 0, error: ''
})
const auth = useAuthStore()
const dirTreeProps = { label: 'name', isLeaf: 'leaf' }

onMounted(loadSchedules)
onBeforeUnmount(() => {
  requestGeneration.invalidate()
  queryController?.abort()
})

async function fetchData() {
  const generation = requestGeneration.next()
  const requestBase = baseCurrency.value
  const requestQuote = quoteCurrency.value
  const requestMonths = selectedMonths.value
  queryController?.abort()
  const controller = new AbortController()
  queryController = controller

  rateData.value = []
  pairResult.value = null
  queryError.value = ''
  queryStatus.value = 'loading'

  try {
    const response = await bffApi.exchangeRate.getPair(requestBase, requestQuote, requestMonths, { signal: controller.signal })
    if (!requestGeneration.isCurrent(generation)
      || baseCurrency.value !== requestBase
      || quoteCurrency.value !== requestQuote
      || selectedMonths.value !== requestMonths) return
    if (response?.base !== requestBase || response?.quote !== requestQuote || !Array.isArray(response?.rates)) {
      throw new Error('匯率服務回傳的幣別或資料格式不符。')
    }
    pairResult.value = response
    rateData.value = response.rates
    queryStatus.value = response.rates.length ? 'ready' : 'empty'
  } catch (error) {
    if (!requestGeneration.isCurrent(generation)) return
    queryError.value = apiErrorMessage(error, '匯率查詢失敗，請稍後重試。')
    queryStatus.value = 'error'
  } finally {
    if (requestGeneration.isCurrent(generation)) queryController = null
  }
}

watch([baseCurrency, quoteCurrency, selectedMonths], () => { void fetchData() }, { immediate: true })

function swapCurrencies() {
  const previousBase = baseCurrency.value
  baseCurrency.value = quoteCurrency.value
  quoteCurrency.value = previousBase
}

const pairTitle = computed(() => buildPairTitle(baseCurrency.value, quoteCurrency.value))
const queryIdentity = computed(() => `${baseCurrency.value}-${quoteCurrency.value}-${selectedMonths.value}`)
const stats = computed(() => pairResult.value?.stats ?? null)
const currencyName = code => currencyLabel(code).split(' ')[0]
const basisLabel = computed(() => {
  if (pairResult.value?.basis === 'SPOT') return '即期牌價'
  if (pairResult.value?.basis !== 'CASH') return '無牌價類別'
  const other = baseCurrency.value === 'KRW' ? quoteCurrency.value : baseCurrency.value
  return other === 'TWD' ? '韓圓現金牌價' : `韓圓現金、${currencyName(other)}即期`
})
const latestRate = computed(() => rateData.value.at(-1))
const unitLabel = computed(() => `每 1 ${baseCurrency.value} 折合 ${quoteCurrency.value}`)
const buyRateLabel = computed(() => `${pairResult.value?.derived ? '參考' : '銀行'}買入${currencyName(baseCurrency.value)}`)
const sellRateLabel = computed(() => `${pairResult.value?.derived ? '參考' : '銀行'}賣出${currencyName(baseCurrency.value)}`)

function formatRate(value) {
  return formatPairRate(value, baseCurrency.value, quoteCurrency.value)
}

function formatRateFull(value) {
  return formatPairRate(value, baseCurrency.value, quoteCurrency.value, { fullPrecision: true })
}

async function onBackfill() {
  const requestBase = baseCurrency.value
  const requestQuote = quoteCurrency.value
  backfilling.value = true
  try {
    const result = await bffApi.exchangeRate.backfillPair(requestBase, requestQuote)
    const counts = result?.counts
    if (!counts || typeof counts !== 'object' || Array.isArray(counts)) throw new Error('匯率回補回應格式無效。')
    const summary = Object.entries(counts).map(([code, count]) => `${code} ${count} 筆`).join('、')
    if (summary && Object.values(counts).every(count => count > 0)) {
      ElMessage.success(`已處理 ${summary}`)
    } else {
      ElMessage.warning(`部分幣別未取得回補資料。 ${summary}`)
    }
    if (baseCurrency.value === requestBase && quoteCurrency.value === requestQuote) await fetchData()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error, '匯率回補失敗，請稍後重試。'))
  } finally {
    backfilling.value = false
  }
}

const mainChartOption = computed(() => {
  const data = rateData.value
  if (!data.length) return {}
  return {
    tooltip: {
      trigger: 'axis',
      formatter: params => {
        if (!params?.length) return ''
        const p = params[0]
        const d = data[p.dataIndex]
        if (!d) return ''
        let s = `<strong>${p.axisValue}</strong><br/>`
        s += `中間價：1 ${baseCurrency.value} = ${formatRateFull(d.midRate)} ${quoteCurrency.value}<br/>`
        if (d.buyRate != null) s += `${buyRateLabel.value}：${formatRateFull(d.buyRate)}<br/>`
        if (d.sellRate != null) s += `${sellRateLabel.value}：${formatRateFull(d.sellRate)}<br/>`
        if (d.spread != null) s += `價差：${formatRateFull(d.spread)}`
        return s
      }
    },
    grid: { left: 10, right: 46, top: 36, bottom: 42, containLabel: true },
    xAxis: {
      type: 'category',
      data: data.map(d => d.rateDate),
      axisLabel: { rotate: 30, fontSize: 11 }
    },
    yAxis: {
      type: 'value',
      scale: true,
      // Leave room for the low marker above the date labels, even in a short range.
      boundaryGap: ['16%', '5%'],
      axisLabel: { formatter: v => formatRate(v) }
    },
    dataZoom: [
      { type: 'inside', start: 0, end: 100 },
      { type: 'slider', start: 0, end: 100, height: 20, bottom: 10 }
    ],
    series: [{
      name: pairTitle.value,
      type: 'line',
      data: data.map(d => d.midRate),
      smooth: false,
      symbol: 'none',
      lineStyle: { width: 1.5, color: '#3b82f6' },
      areaStyle: {
        color: {
          type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(59,130,246,0.2)' },
            { offset: 1, color: 'rgba(59,130,246,0)' }
          ]
        }
      },
      markPoint: {
        symbol: 'circle',
        symbolSize: 7,
        itemStyle: { color: '#366bcd' },
        label: {
          color: '#fff', backgroundColor: '#366bcd', borderRadius: 4, padding: [4, 6],
          formatter: point => `${point.name} ${formatRate(point.value)}`, fontSize: 11
        },
        data: [
          { name: '最高', coord: [stats.value.maxDate, stats.value.max], value: stats.value.max, label: { position: 'top' } },
          { name: '最低', coord: [stats.value.minDate, stats.value.min], value: stats.value.min, label: { position: 'bottom' } }
        ]
      },
      markLine: {
        data: stats.value?.avg == null ? [] : [{ name: '區間平均', yAxis: stats.value.avg }],
        label: { position: 'insideEndTop', formatter: () => `平均 ${formatRate(stats.value?.avg)}` }
      }
    }]
  }
})

// ===== 手動匯出（指定區間、瀏覽器另存）=====

function openExport() {
  const data = rateData.value
  if (!data.length) return
  const start = data[0].rateDate
  const end = data[data.length - 1].rateDate
  exportDialog.range = [start, end]
  exportDialog.visible = true
}

async function onExport() {
  const [start, end] = exportDialog.range ?? []
  if (!start || !end) {
    ElMessage.warning('請選擇匯出時間區間')
    return
  }
  const requestBase = baseCurrency.value
  const requestQuote = quoteCurrency.value
  exporting.value = true
  try {
    const blob = await bffApi.exchangeRate.exportPair(start, end, requestBase, requestQuote)
    const filename = `${requestBase}_${requestQuote}_${start.replaceAll('-', '')}_${end.replaceAll('-', '')}.xlsx`
    const saved = await saveBlob(blob, filename)
    if (saved) {
      ElMessage.success('匯出完成')
      exportDialog.visible = false
    }
  } catch (error) {
    ElMessage.error(apiErrorMessage(error, '匯出失敗，請稍後重試。'))
  } finally {
    exporting.value = false
  }
}

/**
 * 優先開啟系統「另存新檔」對話框讓使用者選目錄；不支援時退回一般下載。
 * 回傳 false 代表使用者主動取消（不顯示成功訊息）。
 */
async function saveBlob(blob, filename) {
  if (canPickDirectory) {
    try {
      const handle = await window.showSaveFilePicker({
        suggestedName: filename,
        types: [{
          description: 'Excel 活頁簿',
          accept: { 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet': ['.xlsx'] }
        }]
      })
      const writable = await handle.createWritable()
      await writable.write(blob)
      await writable.close()
      return true
    } catch (e) {
      if (e?.name === 'AbortError') return false   // 使用者按取消
      // 其他錯誤（權限、沙箱等）退回一般下載，功能不中斷
    }
  }
  downloadBlob(blob, filename)
  return true
}

function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

// ===== 獨立排程自動匯出 =====

async function loadSchedules() {
  if (scheduleLoadInFlight.value) return false
  scheduleLoadInFlight.value = true
  scheduleLoading.value = true
  scheduleLoadError.value = ''
  try {
    const response = requireExportScheduleList(await bffApi.exchangeRate.getExportSchedules(), { requireRangeMonths: true })
    schedules.value = response.schedules
    baseDir.value = response.baseDir || ''
    gdriveRemote.value = response.gdriveRemote || ''
    return true
  } catch (error) {
    scheduleLoadError.value = getExportScheduleError(error, '排程清單載入失敗')
    return false
  } finally {
    scheduleLoading.value = false
    scheduleLoadInFlight.value = false
  }
}

function applyScheduleList(response) {
  const canonical = requireExportScheduleList(response, { requireRangeMonths: true })
  schedules.value = canonical.schedules
  baseDir.value = canonical.baseDir || ''
  gdriveRemote.value = canonical.gdriveRemote || ''
}

function openNewSchedule() {
  if (scheduleMutationBusy.value || scheduleLoading.value || scheduleLoadError.value || schedules.value.length >= MAX_EXPORT_SCHEDULES) return
  scheduleDialog.mode = 'create'
  scheduleDialog.draft = { ...createExportScheduleDraft(null, { includeRangeMonths: true }), gdriveRemote: gdriveRemote.value }
  scheduleDialog.visible = true
}

function openEditSchedule(item) {
  if (scheduleMutationBusy.value || scheduleLoading.value || scheduleLoadError.value) return
  scheduleDialog.mode = 'edit'
  scheduleDialog.draft = { ...createExportScheduleDraft(item, { includeRangeMonths: true }), gdriveRemote: gdriveRemote.value }
  scheduleDialog.visible = true
}

function cancelScheduleDialog() {
  if (scheduleMutationBusy.value) return
  scheduleDialog.visible = false
  scheduleDialog.draft = null
  dirPicker.visible = false
}

function closeScheduleDialog(done) {
  if (scheduleMutationBusy.value) return
  scheduleDialog.draft = null
  dirPicker.visible = false
  done()
}

async function saveSchedule() {
  const draft = scheduleDialog.draft
  if (!draft || scheduleMutationBusy.value || scheduleLoadError.value) return
  let payload
  try {
    payload = buildExportSchedulePayload(draft, { isConfiguredAdmin: auth.isConfiguredAdmin })
  } catch (error) {
    ElMessage.warning(error.message)
    return
  }

  scheduleMutationBusy.value = true
  activeScheduleId.value = draft.id
  activeScheduleAction.value = 'save'
  let requestSucceeded = false
  try {
    const response = scheduleDialog.mode === 'create'
      ? await bffApi.exchangeRate.createExportSchedule(payload)
      : await bffApi.exchangeRate.updateExportSchedule(draft.id, payload)
    requestSucceeded = true
    applyScheduleList(response)
    scheduleDialog.visible = false
    scheduleDialog.draft = null
    dirPicker.visible = false
    ElMessage.success(scheduleDialog.mode === 'create' ? '排程已新增' : '排程設定已儲存')
    showGdriveSelfCheckWarning(response.gdriveSelfCheckWarning)
  } catch (error) {
    ElMessage.error(`儲存失敗：${getExportScheduleError(error, '請稍後再試')}`)
    if (requestSucceeded) await loadSchedules()
  } finally {
    scheduleMutationBusy.value = false
    activeScheduleId.value = null
    activeScheduleAction.value = ''
  }
}

async function handleDeleteSchedule(item) {
  if (scheduleLoading.value || scheduleMutationBusy.value || scheduleLoadError.value) return
  scheduleMutationBusy.value = true
  activeScheduleId.value = item.id
  activeScheduleAction.value = 'delete'
  let requestSucceeded = false
  try {
    const response = await bffApi.exchangeRate.deleteExportSchedule(item.id)
    requestSucceeded = true
    applyScheduleList(response)
    ElMessage.success('排程已刪除')
    showGdriveSelfCheckWarning(response.gdriveSelfCheckWarning)
  } catch (error) {
    ElMessage.error(`刪除失敗：${getExportScheduleError(error, '請稍後再試')}`)
    if (requestSucceeded) await loadSchedules()
  } finally {
    scheduleMutationBusy.value = false
    activeScheduleId.value = null
    activeScheduleAction.value = ''
  }
}

async function handleRunNow(item) {
  if (scheduleLoading.value || scheduleMutationBusy.value || scheduleLoadError.value) return
  scheduleMutationBusy.value = true
  activeScheduleId.value = item.id
  activeScheduleAction.value = 'run'
  try {
    const result = await bffApi.exchangeRate.runExportScheduleNow(item.id)
    showDualExportResult({ jsonPath: result.jsonPath, xlsxPath: result.path, gdriveStatus: result.gdriveStatus })
    await loadSchedules()
  } catch (error) {
    ElMessage.error(`立即匯出失敗：${getExportScheduleError(error, '請確認目錄與權限')}`)
  } finally {
    scheduleMutationBusy.value = false
    activeScheduleId.value = null
    activeScheduleAction.value = ''
  }
}

// 雙模式資料夾選擇器（Task 243，沿用 Task 241 於 CrawlerDataView 的寫法）
const dirPickerTitle = computed(() =>
  dirPicker.mode === 'gdrive' ? '選擇 Google Drive 資料夾' : '選擇輸出資料夾')

// 兩種 mode 的分隔符不同：Drive 基底是 `remote:`（已含冒號，後面直接接子路徑），
// 本機基底是 `/home/steven`（需要 `/` 分隔）。混用會顯示成 `GDriveOutput:/投資理財`——
// 多一個斜線、不是 rclone 的路徑格式，會誤導使用者。
const dirPickerPreview = computed(() => {
  const isGdrive = dirPicker.mode === 'gdrive'
  const base = dirPicker.baseDir
    || (isGdrive ? (scheduleDialog.draft?.gdriveRemote || gdriveRemote.value || 'GDriveOutput') + ':' : (baseDir.value || '/home/steven'))
  const parts = [dirPicker.picked, (dirPicker.newSub || '').trim()].filter(Boolean)
  const joined = parts.join('/')
  if (!joined) return base
  return isGdrive ? base + joined : base + '/' + joined
})

function openDirPicker(mode = 'local') {
  if (scheduleMutationBusy.value || !scheduleDialog.draft || (mode === 'gdrive' && !auth.isConfiguredAdmin)) return
  dirPicker.mode = mode
  dirPicker.picked = (mode === 'gdrive' ? scheduleDialog.draft.gdriveSubpath : scheduleDialog.draft.outputSubpath) || ''
  dirPicker.newSub = ''
  dirPicker.baseDir = ''         // 兩種 mode 的基底不同，重開時一律重新取
  dirPicker.error = ''
  dirPicker.treeKey++            // 強制 el-tree 重新懶載入 root
  dirPicker.visible = true
}

// el-tree 懶載入：level 0 以家目錄為單一 root；其餘列該節點子目錄
async function loadDirNode(node, resolve) {
  const browse = dirPicker.mode === 'gdrive'
    ? bffApi.exchangeRate.browseGdriveExportDir
    : bffApi.exchangeRate.browseExportDir
  try {
    if (node.level === 0) {
      const res = await browse('')
      dirPicker.baseDir = res.baseDir || ''
      dirPicker.error = ''
      resolve([{ name: res.baseDir || '/', path: '', key: '__root__', leaf: false }])
      return
    }
    const res = await browse(node.data.path || '')
    resolve((res.directories || []).map(d => ({ name: d.name, path: d.path, key: d.path, leaf: false })))
  } catch (e) {
    dirPicker.error = getExportScheduleError(e, dirPicker.mode === 'gdrive' ? 'Google Drive 資料夾讀取失敗' : '輸出資料夾讀取失敗')
    resolve([])
  }
}

const onDirNodeClick = (data) => { dirPicker.picked = data.path || '' }

function confirmDirPick() {
  if (scheduleMutationBusy.value || !scheduleDialog.draft) return
  let p = dirPicker.picked || ''
  const sub = (dirPicker.newSub || '').trim().replace(/^\/+|\/+$/g, '')
  if (sub) p = p ? `${p}/${sub}` : sub
  if (dirPicker.mode === 'gdrive') scheduleDialog.draft.gdriveSubpath = p
  else scheduleDialog.draft.outputSubpath = p
  dirPicker.visible = false
}

const spreadChartOption = computed(() => {
  const data = rateData.value
  if (!data.length) return {}
  return {
    tooltip: {
      trigger: 'axis',
      formatter: params => {
        if (!params?.length) return ''
        const point = params[0]
        const row = data[point.dataIndex]
        return row ? `<strong>${row.rateDate}</strong><br/>每 1 ${baseCurrency.value} 的價差：${formatRateFull(row.spread)} ${quoteCurrency.value}` : ''
      }
    },
    grid: { left: 6, right: 16, top: 12, bottom: 8, containLabel: true },
    xAxis: { type: 'category', data: data.map(d => d.rateDate), axisLabel: { rotate: 30, fontSize: 10 } },
    yAxis: { type: 'value', scale: true, axisLabel: { formatter: v => formatRate(v) } },
    series: [
      { name: `${pairTitle.value} 價差`, type: 'line', data: data.map(d => d.spread), symbol: 'none', lineStyle: { width: 1.5, color: '#d97706' }, areaStyle: { color: 'rgba(217,119,6,0.08)' } }
    ]
  }
})
</script>

<style scoped>
.exchange-rate-page { display: flex; flex-direction: column; gap: 16px; min-width: 0; }
.pair-selector-card :deep(.el-card__body) { padding: 12px 16px; }
.pair-controls { display: grid; grid-template-columns: 150px 38px 150px minmax(250px, 1fr); gap: 12px; align-items: center; }
.currency-field { min-width: 0; }
.currency-field label { display: block; margin: 0 0 4px 2px; color: #64748b; font-size: 12px; line-height: 16px; }
.currency-select { width: 100%; }
.pair-swap-button { align-self: end; margin-bottom: 1px; color: #2563eb; font-size: 19px; }
.equivalence-panel { min-width: 0; padding-left: 16px; border-left: 1px solid #e2e8f0; }
.equivalence-main { display: flex; align-items: baseline; gap: 7px; color: #475569; font-size: 15px; white-space: nowrap; }
.equivalence-main strong { color: #1e293b; font-size: 24px; font-variant-numeric: tabular-nums; }
.equivalence-equals { color: #94a3b8; }
.equivalence-meta { display: flex; align-items: center; gap: 9px; margin-top: 5px; color: #64748b; font-size: 12px; flex-wrap: wrap; }
.reference-note { color: #64748b; }
.equivalence-placeholder, .equivalence-error { color: #64748b; font-size: 13px; }
.equivalence-error { color: #dc2626; }
.kpi-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; }
.kpi-card { min-width: 0; text-align: center; }
.kpi-card :deep(.el-card__body) { padding: 14px 12px; }
.kpi-value { font-size: clamp(18px, 2vw, 24px); font-weight: 700; color: #1e293b; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-variant-numeric: tabular-nums; }
.buy-value { color: #16a34a; }
.sell-value { color: #dc2626; }
.chart-card-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.chart-pair-label { margin-left: 8px; color: #64748b; font-size: 13px; font-weight: 500; }
.chart-actions { display: flex; align-items: center; justify-content: flex-end; gap: 8px; flex-wrap: wrap; }
.range-buttons { display: flex; flex-wrap: wrap; }
.analysis-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.schedule-pair-note { margin-bottom: 12px; }
.section-title { font-size: 15px; font-weight: 600; }
.kpi-label { font-size: 13px; color: #64748b; margin-bottom: 4px; }
.kpi-sub { font-size: 12px; color: #64748b; margin-top: 4px; }
.dialog-note { font-size: 12px; color: #64748b; line-height: 1.6; }
.schedule-row { padding: 12px 0; border-bottom: 1px solid var(--el-border-color-lighter); line-height: 1.7; }
.schedule-row-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 6px; }
.schedule-form { margin-bottom: 4px; }
.schedule-hint { font-size: 12px; color: #94a3b8; line-height: 1.6; }
.schedule-hint code { background: #f1f5f9; color: #475569; padding: 1px 5px; border-radius: 4px; font-size: 11px; }
.schedule-status { margin-top: 8px; font-size: 12px; color: #64748b; }
.dir-picker-path { font-size: 13px; color: #475569; margin-bottom: 10px; }
.dir-picker-path code { background: #f1f5f9; color: #0f172a; padding: 2px 6px; border-radius: 4px; word-break: break-all; }
.dir-tree { max-height: 340px; overflow: auto; border: 1px solid #e2e8f0; border-radius: 6px; padding: 6px; }
.dir-new-sub { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.dir-new-sub .dns-label { font-size: 13px; color: #475569; white-space: nowrap; }

@media (max-width: 920px) {
  .pair-controls { grid-template-columns: minmax(0, 1fr) 32px minmax(0, 1fr); }
  .equivalence-panel { grid-column: 1 / -1; padding: 9px 0 0; border-left: 0; border-top: 1px solid #e2e8f0; }
  .kpi-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 620px) {
  .pair-selector-card :deep(.el-card__body) { padding: 11px 12px; }
  .pair-controls { gap: 7px; }
  .equivalence-main { flex-wrap: wrap; }
  .chart-card-header { align-items: flex-start; }
  .chart-actions { justify-content: flex-start; }
  .analysis-grid { grid-template-columns: 1fr; }
  .schedule-row-head { align-items: flex-start; flex-direction: column; }
  .schedule-row-head > div:last-child { flex-wrap: wrap; }
  .dir-new-sub { align-items: stretch; flex-direction: column; }
  .dir-new-sub .el-input { width: 100% !important; }
}
</style>
