<template>
  <div>
    <el-card>
      <template #header>
        <div style="display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px">
          <div style="display:flex;align-items:baseline;gap:14px;flex-wrap:wrap">
            <span class="section-title">{{ cardTitle }}</span>
            <span v-if="isIntraday && intradayPrevClose != null"
                  style="display:flex;align-items:baseline;gap:12px;font-size:13px">
              <span style="color:#64748b">昨收 {{ fmtPoint(intradayPrevClose) }}</span>
              <span :style="{ color: priceColor(intradayChange), fontWeight: 600 }">{{ fmtChange(intradayChange) }}</span>
              <span :style="{ color: priceColor(intradayChange), fontWeight: 600 }">{{ fmtPct(intradayChangePct) }}</span>
            </span>
          </div>
          <div style="display:flex;align-items:center;gap:12px;flex-wrap:wrap">
            <el-select v-model="market" size="small" style="width:150px" @change="onMarketChange">
              <el-option v-for="m in MARKETS" :key="m.value" :label="m.label" :value="m.value" />
            </el-select>
            <el-radio-group v-model="dailyRange" size="small">
              <el-radio-button label="d">當日</el-radio-button>
              <el-radio-button label="1m">1 個月</el-radio-button>
              <el-radio-button label="3m">3 個月</el-radio-button>
              <el-radio-button label="6m">半年</el-radio-button>
              <el-radio-button label="1y">1 年</el-radio-button>
              <el-radio-button label="2y">2 年</el-radio-button>
              <el-radio-button label="5y">5 年</el-radio-button>
              <el-radio-button label="10y">10 年</el-radio-button>
            </el-radio-group>
            <el-button size="small" @click="onRefreshDaily" :loading="dailyRefreshing">
              回補日線（10 年）
            </el-button>
            <!-- 分時（當日）為 transient 資料、非日線 OHLC，與匯出內容不同源，故該模式停用 -->
            <el-tooltip :disabled="!isIntraday" content="「當日」為分時資料，請切換到日線區間再匯出" placement="top">
              <span>
                <el-button size="small" type="primary" :disabled="isIntraday" @click="openExport">
                  匯出 Excel
                </el-button>
              </span>
            </el-tooltip>
          </div>
        </div>
      </template>
      <v-chart v-if="hasDailyData" ref="dailyChartRef" :option="dailyChartOption"
               :update-options="{ notMerge: true }" style="height:480px" autoresize @datazoom="onDailyZoom" />
      <el-empty v-else :description="emptyDesc" />
    </el-card>

    <div style="margin-top:20px;display:flex;align-items:center;gap:6px">
      <el-tooltip :content="showGdpCompareCard ? '隱藏台日韓人均 GDP 比較' : '顯示台日韓人均 GDP 比較'" placement="top">
        <el-icon class="gdp-compare-toggle" @click="showGdpCompareCard = !showGdpCompareCard">
          <component :is="showGdpCompareCard ? Hide : View" />
        </el-icon>
      </el-tooltip>
      <span v-if="!showGdpCompareCard" class="gdp-compare-toggle-label">台日韓人均 GDP 比較（近 40 年）</span>
    </div>

    <el-card v-if="showGdpCompareCard" style="margin-top:8px">
      <template #header>
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span class="section-title">台日韓人均 GDP 比較（近 40 年）</span>
          <el-button size="small" @click="onRefresh" :loading="refreshing">
            回補 GDP（IMF）
          </el-button>
        </div>
      </template>
      <v-chart v-if="hasData" :option="compareChartOption" style="height:520px" autoresize />
      <el-empty v-else description="尚無資料" />
    </el-card>

    <!-- 大盤指數獨立排程（Requirement 45 / Task 464） -->
    <el-card style="margin-top:20px">
      <template #header>
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span class="section-title">⏱️ 排程自動匯出</span>
          <el-button size="small" type="primary" :disabled="schedules.length >= MAX_SCHEDULES"
            @click="openNewSchedule">＋新增排程</el-button>
        </div>
      </template>
      <el-table v-if="schedules.length" :data="schedules" row-key="id" style="width:100%">
        <el-table-column label="排程" min-width="150">
          <template #default="{ row }">
            <strong>{{ row.name || '未命名排程' }}</strong>
            <div class="schedule-status">{{ row.enabled ? '每日啟用' : '已停用' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="執行時間" width="110">
          <template #default="{ row }">{{ formatScheduleTime(row) }}</template>
        </el-table-column>
        <el-table-column label="指數" min-width="190">
          <template #default="{ row }">{{ scheduleMarketLabels(row).join('、') || '尚未選擇' }}</template>
        </el-table-column>
        <el-table-column label="範圍" width="100">
          <template #default="{ row }">{{ scheduleRangeLabel(row.rangeMonths) }}</template>
        </el-table-column>
        <el-table-column label="本機落點" min-width="180">
          <template #default="{ row }">{{ schedule.baseDir || '/home/steven' }}/{{ row.outputSubpath || 'input' }}</template>
        </el-table-column>
        <el-table-column label="Drive／上次狀態" min-width="220">
          <template #default="{ row }">
            <div>{{ row.gdriveEnabled ? `${schedule.gdriveRemote || 'GDriveOutput'}:${row.gdriveSubpath || ''}` : '未啟用' }}</div>
            <div v-if="row.lastRunAt || row.lastRunStatus" class="schedule-status">
              {{ row.lastRunAt || '—' }}　{{ row.lastRunStatus || '' }}
            </div>
            <div v-if="row.gdriveEnabled && (row.gdriveLastRunAt || row.gdriveLastStatus)" class="schedule-status">
              Drive：{{ row.gdriveLastRunAt || '—' }}　{{ row.gdriveLastStatus || '' }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="260" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openEditSchedule(row)">編輯</el-button>
            <el-button size="small" type="danger" plain @click="handleDeleteSchedule(row)">刪除</el-button>
            <el-tooltip :disabled="hasScheduleMarkets(row)" content="請先編輯排程並選擇至少一個指數" placement="top">
              <el-button size="small" type="primary" :loading="runningScheduleId === row.id"
                :disabled="!hasScheduleMarkets(row)" @click="handleRunNow(row)">立即匯出</el-button>
            </el-tooltip>
            <div v-if="!hasScheduleMarkets(row)" class="schedule-status">此排程尚無指數，請先選至少一個指數</div>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else description="尚未建立匯出排程" />
      <div class="schedule-hint" style="margin-top:12px">
        每位使用者最多 {{ MAX_SCHEDULES }} 筆獨立排程。每筆排程可複選指數；每個指數各自產生 JSON 與 Excel。
        檔名為 <code>{指數名}_{使用者ID}[_{排程名}]_YYYYMMDD</code>。
      </div>
      <div class="schedule-hint">
        本機輸出以 <code>{{ schedule.baseDir || '/home/steven' }}</code> 為根；資料夾選擇器會在新增／編輯排程時開啟。
        範圍以執行當日往前推算，檔案含開高低收、四條均線與可用的成交量資料。
      </div>
    </el-card>

    <el-dialog v-model="scheduleDialogVisible" :title="editingScheduleId == null ? '新增匯出排程' : '編輯匯出排程'" width="700px">
      <el-form label-width="110px" class="schedule-form">
        <el-form-item label="排程名稱">
          <el-input v-model="schedule.name" maxlength="20" placeholder="選填，例如早盤／美股" show-word-limit />
        </el-form-item>
        <el-form-item label="每日啟用">
          <el-switch v-model="schedule.enabled" />
        </el-form-item>
        <el-form-item label="執行時間">
          <el-time-picker v-model="schedule.runTime" format="HH:mm" value-format="HH:mm"
            placeholder="選擇每日執行時間" />
        </el-form-item>
        <el-form-item label="指數">
          <el-select v-model="schedule.markets" multiple collapse-tags collapse-tags-tooltip
            placeholder="至少選擇一個指數" style="width:100%">
            <el-option v-for="option in marketOptions" :key="option.value" :label="option.label" :value="option.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="匯出範圍">
          <el-select v-model="schedule.rangeMonths" style="width:180px">
            <el-option v-for="option in rangeMonthOptions" :key="String(option.value)"
              :label="option.label" :value="option.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="輸出資料夾">
          <el-input v-model="schedule.outputSubpath" readonly placeholder="（家目錄根）">
            <template #append><el-button @click="openDirPicker('local')">選擇</el-button></template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="auth.isConfiguredAdmin" label="同步 Google Drive">
          <div style="display:flex;align-items:center;gap:10px;width:100%">
            <el-switch v-model="schedule.gdriveEnabled" />
            <el-input v-model="schedule.gdriveSubpath" readonly placeholder="（尚未選擇 Drive 資料夾）"
              :disabled="!schedule.gdriveEnabled">
              <template #append><el-button :disabled="!schedule.gdriveEnabled" @click="openDirPicker('gdrive')">選擇</el-button></template>
            </el-input>
          </div>
        </el-form-item>
        <div v-if="auth.isConfiguredAdmin" class="schedule-hint">{{ driveSyncHint }}</div>
        <div v-if="schedule.gdriveEnabled && schedule.gdriveSubpath" class="schedule-hint">
          Drive 落點：{{ schedule.gdriveRemote || 'GDriveOutput' }}:{{ schedule.gdriveSubpath }}
        </div>
      </el-form>
      <template #footer>
        <el-button @click="scheduleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingSchedule" @click="saveSchedule">儲存排程</el-button>
      </template>
    </el-dialog>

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
    <el-dialog v-model="exportDialog.visible" :title="`匯出${marketLabel}日線`" width="480px">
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
            單一 Excel 檔、一張工作表（{{ marketLabel }}），欄位為
            <b>日期／開盤／最高／最低／收盤／週線MA5／月線MA20／季線MA60／年線MA240／成交股數／成交金額</b>，依日期遞增；當日該欄無資料則留空。
            四條均線＝該日含當日往前對應交易日數（5／20／60／240）的收盤均價（與上方圖表的四條線同值）。
            成交股數／成交金額直接取自資料庫既有欄位（不重算）；除集中市場外的 code-keyed 指數無落地成交金額資料，該欄留空。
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
import { LineChart, BarChart } from 'echarts/charts'
import {
  TitleComponent, TooltipComponent, LegendComponent,
  GridComponent, DataZoomComponent, MarkPointComponent
} from 'echarts/components'
import VChart from 'vue-echarts'
import { bffApi, apiErrorMessage } from '@/api'
import { showGdriveSelfCheckWarning } from '@/utils/gdriveSelfCheck'
import { driveSyncHint, showDualExportResult } from '@/utils/dualExportMessage'
import { useAuthStore } from '@/stores/authStore'
import { ElMessage, ElMessageBox } from 'element-plus'
import { View, Hide } from '@element-plus/icons-vue'

use([CanvasRenderer, LineChart, BarChart, TitleComponent, TooltipComponent, LegendComponent,
     GridComponent, DataZoomComponent, MarkPointComponent])

const years = ref([])
const gdp = ref([])
const japanGdp = ref([])
const koreaGdp = ref([])
const twGrowth = ref([])
const jpGrowth = ref([])
const krGrowth = ref([])
const refreshing = ref(false)
const showGdpCompareCard = ref(false) // 台日韓人均 GDP 比較圖預設隱藏，點左側小圖示鍵切換顯示

// 指數日線（近 10 年）— 可切換台股集中／櫃買市場與海外市場
const MARKETS = [
  { value: 'TWSE',  label: '台股集中市場' },
  { value: 'TPEX',  label: '台股櫃買市場' },
  { value: 'DJI',   label: '道瓊工業' },
  { value: 'SPX',   label: '標普 500' },
  { value: 'IXIC',  label: '那斯達克綜合' },
  { value: 'SOX',   label: '費城半導體' },
  { value: 'FTSE',  label: '英國富時 100' },
  { value: 'DAX',   label: '德國 DAX' },
  { value: 'KOSPI', label: '韓國 KOSPI' },
  { value: 'N225',  label: '日經 225' }
]
const market = ref('TWSE')
const marketLabel = computed(() => MARKETS.find(m => m.value === market.value)?.label ?? '台股集中市場')
const dailyDates = ref([])
const dailyCloses = ref([])
const dailyMa5 = ref([])      // 週線（MA5＝台股慣例的 5 個交易日，非日曆週；Task 285）
const dailyMa20 = ref([])
const dailyMa60 = ref([])
const dailyMa240 = ref([])
const dailyVolumes = ref([])      // 成交量（股）：TWSE=成交股數；其餘 code-keyed（含 TPEX）=成交量（Task 288）
const dailyTurnovers = ref([])    // 成交金額（元）：僅 TWSE 非空；其餘 code-keyed 恆全 null
const dailyHasVolume = ref(false) // 該指數整段是否有成交量資料（由 BFF 判定，決定成交量子圖顯示與否）
const dailyRange = ref('1y')
const dailyRefreshing = ref(false)
const dailyChartRef = ref(null)
// 使用者手動拖曳縮放後的 [start,end]%；null＝跟隨區間按鈕預設（最高/最低標記只在可視區間內計算）
const dailyZoomPct = ref(null)

// 「當日」分時（盤中即時 / 盤後最後交易日）
const intradayTimes = ref([])
const intradayCloses = ref([])
const intradayDate = ref(null)
const intradayPrevClose = ref(null)   // 昨日收盤（BFF 由日線表算，與觀察清單同一事實來源）
const intradayChange = ref(null)      // 漲跌＝最新點位 − 昨收
const intradayChangePct = ref(null)   // 漲跌%
const isIntraday = computed(() => dailyRange.value === 'd')

const hasData = computed(() => years.value.length > 0)
const hasDailyData = computed(() =>
  isIntraday.value ? intradayTimes.value.length > 0 : dailyDates.value.length > 0)

const cardTitle = computed(() =>
  isIntraday.value
    ? `${marketLabel.value}當日走勢${intradayDate.value ? `（${intradayDate.value}）` : ''}`
    : `${marketLabel.value}每日收盤（近 10 年，含週線/月線/季線/年線${dailyHasVolume.value ? '與成交量' : ''}）`)
const emptyDesc = computed(() =>
  isIntraday.value
    ? `尚無${marketLabel.value}當日分時資料`
    : `尚無${marketLabel.value}日線資料，請先按「回補日線（10 年）」`)

function num(v) { return v == null ? null : Number(v) }
function lastOf(arr) { for (let i = arr.length - 1; i >= 0; i--) { if (arr[i] != null) return arr[i] } return null }

// 在可視索引區間 [lo, hi] 內找收盤「最高 / 最低」點，回傳 ECharts markPoint data（紅最高、綠最低，符合紅漲綠跌）
// coord 以類別字串（labels[i]）定位，避免 dataZoom filterMode:'filter' 重新索引後絕對索引對不準
// xlabel = labels[i]＝日線模式為日期、當日模式為 HH:mm 時間（標籤第二行直接顯示，不必分支）
function maxMinMarkPoints(data, labels, lo, hi) {
  let maxI = -1, minI = -1, maxV = -Infinity, minV = Infinity
  for (let i = lo; i <= hi; i++) {
    const v = data[i]
    if (v == null) continue
    if (v > maxV) { maxV = v; maxI = i }
    if (v < minV) { minV = v; minI = i }
  }
  if (maxI < 0) return []
  const fmt = v => Math.round(v).toLocaleString()
  const span = Math.max(1, hi - lo)
  // 標籤色塊位置依該點在可視窗的水平位置避邊：靠右→放左、靠左→放右、其餘上下（最高在下、最低在上，避免撞到頂部 legend / 底部縮放軸）
  const pos = (i, isMax) => {
    const fx = (i - lo) / span
    if (fx > 0.82) return 'left'
    if (fx < 0.18) return 'right'
    return isMax ? 'bottom' : 'top'
  }
  const mk = (i, v, isMax) => ({
    name: isMax ? '最高' : '最低',
    coord: [labels[i], v],
    value: fmt(v),
    xlabel: labels[i],
    itemStyle: { color: isMax ? '#dc2626' : '#16a34a' },
    label: { position: pos(i, isMax), backgroundColor: isMax ? '#dc2626' : '#16a34a' }
  })
  const pts = [mk(maxI, maxV, true)]
  if (minI !== maxI) pts.push(mk(minI, minV, false))
  return pts
}

// 當日昨收/漲跌顯示（指數為點位、不帶 $；紅漲綠跌比照觀察清單 priceColor）
function fmtPoint(v) { return v == null ? '—' : Number(v).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }) }
function fmtChange(v) {
  if (v == null) return '—'
  const n = Number(v), sign = n > 0 ? '▲' : n < 0 ? '▼' : ''
  return `${sign}${Math.abs(n).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}
function fmtPct(v) { if (v == null) return '—'; const n = Number(v); return `${n > 0 ? '+' : ''}${n.toFixed(2)}%` }
function priceColor(v) { if (v == null) return '#475569'; const n = Number(v); return n > 0 ? '#dc2626' : n < 0 ? '#16a34a' : '#475569' }

async function fetchData() {
  try {
    const res = await bffApi.gdpTwse.get(40)
    years.value = res.years ?? []
    gdp.value = (res.gdpPerCapitaUsd ?? []).map(num)
    japanGdp.value = (res.japanGdpPerCapitaUsd ?? []).map(num)
    koreaGdp.value = (res.koreaGdpPerCapitaUsd ?? []).map(num)
    twGrowth.value = (res.taiwanGdpGrowthRate ?? []).map(num)
    jpGrowth.value = (res.japanGdpGrowthRate ?? []).map(num)
    krGrowth.value = (res.koreaGdpGrowthRate ?? []).map(num)
  } catch {}
}

async function fetchDailyData() {
  try {
    const res = await bffApi.gdpTwse.getIndexDaily(market.value, 10)
    dailyDates.value = res.dates ?? []
    dailyCloses.value = (res.closes ?? []).map(num)
    dailyMa5.value = (res.ma5 ?? []).map(num)
    dailyMa20.value = (res.ma20 ?? []).map(num)
    dailyMa60.value = (res.ma60 ?? []).map(num)
    dailyMa240.value = (res.ma240 ?? []).map(num)
    dailyVolumes.value = (res.volumes ?? []).map(num)
    dailyTurnovers.value = (res.turnovers ?? []).map(num)
    dailyHasVolume.value = !!res.hasVolume
  } catch {}
}

async function fetchIntraday() {
  try {
    const res = await bffApi.gdpTwse.getIndexIntraday(market.value)
    intradayTimes.value = res.times ?? []
    intradayCloses.value = (res.closes ?? []).map(num)
    intradayDate.value = res.tradingDate ?? null
    intradayPrevClose.value = num(res.previousClose)
    intradayChange.value = num(res.change)
    intradayChangePct.value = num(res.changePercent)
  } catch {}
}

function onMarketChange() {
  // 日線（含 MA 水平線值）必抓；當日模式同時重抓分時
  dailyZoomPct.value = null
  fetchDailyData()
  if (isIntraday.value) fetchIntraday()
}

// 切換區間：清掉手動縮放，最高/最低標記回到該區間預設窗；切到「當日」即時抓分時（每次切入都重抓以反映最新）
watch(dailyRange, v => { dailyZoomPct.value = null; if (v === 'd') fetchIntraday() })

onMounted(() => {
  // 排程設定與兩張圖各自獨立，並行載入；設定讀取失敗不影響圖表
  Promise.allSettled([fetchData(), fetchDailyData(), loadSchedule()])
})

// ===== Excel 匯出（Requirement 45 / Task 216）=====

const exporting = ref(false)
const exportDialog = reactive({ visible: false, range: [] })

// File System Access API：可讓使用者自選存檔目錄；Safari／舊版瀏覽器沒有，退回一般下載
const canPickDirectory = typeof window !== 'undefined' && 'showSaveFilePicker' in window

function openExport() {
  // 預設帶入目前圖表可視區間（含手動拖曳後的縮放結果），與畫面所見一致
  const dates = dailyDates.value
  if (!dates.length) {
    ElMessage.warning('尚無日線資料，請先按「回補日線（10 年）」')
    return
  }
  const ez = effectiveDailyZoom.value
  const lo = Math.max(0, Math.floor((ez.start / 100) * (dates.length - 1)))
  const hi = Math.min(dates.length - 1, Math.ceil((ez.end / 100) * (dates.length - 1)))
  exportDialog.range = [dates[lo], dates[hi]]
  exportDialog.visible = true
}

async function onExport() {
  const [start, end] = exportDialog.range ?? []
  if (!start || !end) {
    ElMessage.warning('請選擇匯出時間區間')
    return
  }
  exporting.value = true
  try {
    const blob = await bffApi.gdpTwse.exportExcel(market.value, start, end)
    const filename = `${marketLabel.value}_${start.replaceAll('-', '')}_${end.replaceAll('-', '')}.xlsx`
    const saved = await saveBlob(blob, filename)
    if (saved) {
      ElMessage.success('匯出完成')
      exportDialog.visible = false
    }
  } catch {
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

// ===== 大盤指數獨立排程 =====

const MAX_SCHEDULES = 10
const schedules = ref([])
const marketOptions = ref([])
const scheduleDialogVisible = ref(false)
const editingScheduleId = ref(null)
const savingSchedule = ref(false)
const runningScheduleId = ref(null)
const schedule = reactive({
  name: '', enabled: false, runTime: '08:00', markets: [],
  outputSubpath: 'input', rangeMonths: 120, baseDir: '',
  gdriveEnabled: false, gdriveSubpath: '', gdriveRemote: ''
})

// 全部十年以 120（月）表示而非 null：Element Plus 的 el-select 預設把 null 當成 empty value，
// 綁 null 會顯示灰色 placeholder 而非「全部十年」，使用者無法分辨「已選」與「尚未選擇」（同 Task 203／204）。
const ALL_TEN_YEARS_MONTHS = 120
const rangeMonthOptions = [
  { label: '近 1 個月', value: 1 },
  { label: '近 3 個月', value: 3 },
  { label: '近 6 個月', value: 6 },
  { label: '近 1 年', value: 12 },
  { label: '近 3 年', value: 36 },
  { label: '近 5 年', value: 60 },
  { label: '全部十年', value: ALL_TEN_YEARS_MONTHS }
]

// 輸出資料夾選擇器（檔案總管式樹狀）
// mode：'local'＝本機家目錄樹、'gdrive'＝Drive remote 樹（回傳形狀相同，共用同一棵 el-tree）
const dirPicker = reactive({
  visible: false, mode: 'local', baseDir: '', picked: '', newSub: '', treeKey: 0, error: ''
})
const auth = useAuthStore()
const dirTreeProps = { label: 'name', isLeaf: 'leaf' }

async function loadSchedule() {
  const s = await bffApi.gdpTwse.getExportSchedules()
  schedules.value = Array.isArray(s.schedules) ? s.schedules : []
  marketOptions.value = Array.isArray(s.marketOptions) ? s.marketOptions : []
  schedule.baseDir = s.baseDir ?? ''
  schedule.gdriveRemote = s.gdriveRemote ?? ''
  return s
}

function blankScheduleDraft() {
  return {
    name: '', enabled: false, runTime: '08:00', markets: [],
    outputSubpath: 'input', rangeMonths: ALL_TEN_YEARS_MONTHS,
    gdriveEnabled: false, gdriveSubpath: '', gdriveRemote: schedule.gdriveRemote
  }
}

function openNewSchedule() {
  if (schedules.value.length >= MAX_SCHEDULES) {
    ElMessage.warning(`每位使用者最多建立 ${MAX_SCHEDULES} 筆排程`)
    return
  }
  editingScheduleId.value = null
  Object.assign(schedule, blankScheduleDraft())
  scheduleDialogVisible.value = true
}

function openEditSchedule(row) {
  editingScheduleId.value = row.id
  Object.assign(schedule, {
    ...blankScheduleDraft(),
    name: row.name ?? '', enabled: !!row.enabled,
    runTime: formatScheduleTime(row), markets: Array.isArray(row.markets) ? [...row.markets] : [],
    outputSubpath: row.outputSubpath ?? 'input',
    rangeMonths: row.rangeMonths ?? ALL_TEN_YEARS_MONTHS,
    gdriveEnabled: !!row.gdriveEnabled, gdriveSubpath: row.gdriveSubpath ?? ''
  })
  scheduleDialogVisible.value = true
}

function formatScheduleTime(row) {
  return `${String(row.runHour ?? 8).padStart(2, '0')}:${String(row.runMinute ?? 0).padStart(2, '0')}`
}

function scheduleMarketLabels(row) {
  const labels = new Map(marketOptions.value.map(option => [option.value, option.label]))
  return (row.markets || []).map(value => labels.get(value) || value)
}

function hasScheduleMarkets(row) {
  return Array.isArray(row?.markets) && row.markets.length > 0
}

function scheduleRangeLabel(value) {
  return rangeMonthOptions.find(option => option.value === value)?.label || '全部十年'
}

async function saveSchedule() {
  if (!schedule.runTime) {
    ElMessage.warning('請選擇每日執行時間')
    return
  }
  if (!schedule.markets.length) {
    ElMessage.warning('請至少選擇一個指數')
    return
  }
  if (schedule.gdriveEnabled && !(schedule.gdriveSubpath || '').trim()) {
    ElMessage.warning('已開啟 Google Drive 同步時，必須選擇 Drive 目標資料夾')
    return
  }
  savingSchedule.value = true
  try {
    const [runHour, runMinute] = schedule.runTime.split(':').map(Number)
    const payload = {
      name: (schedule.name || '').trim() || null,
      enabled: !!schedule.enabled,
      runHour, runMinute,
      markets: [...schedule.markets],
      rangeMonths: schedule.rangeMonths,
      outputSubpath: (schedule.outputSubpath || 'input').trim(),
      gdriveEnabled: schedule.gdriveEnabled,
      gdriveSubpath: (schedule.gdriveSubpath || '').trim()
    }
    const result = editingScheduleId.value == null
      ? await bffApi.gdpTwse.createExportSchedule(payload)
      : await bffApi.gdpTwse.updateExportSchedule(editingScheduleId.value, payload)
    await loadSchedule()
    scheduleDialogVisible.value = false
    ElMessage.success('排程已儲存')
    showGdriveSelfCheckWarning(result.gdriveSelfCheckWarning)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e, '儲存失敗，請稍後再試'))
  } finally {
    savingSchedule.value = false
  }
}

async function handleDeleteSchedule(row) {
  try {
    await ElMessageBox.confirm(`確定刪除「${row.name || '未命名排程'}」嗎？`, '刪除排程', { type: 'warning' })
    await bffApi.gdpTwse.deleteExportSchedule(row.id)
    await loadSchedule()
    ElMessage.success('排程已刪除')
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(apiErrorMessage(e, '刪除失敗，請稍後再試'))
  }
}

async function handleRunNow(row) {
  if (!hasScheduleMarkets(row)) {
    ElMessage.warning('此排程尚未選擇指數，請先編輯並選擇至少一個指數')
    return
  }
  runningScheduleId.value = row.id
  try {
    const result = await bffApi.gdpTwse.runExportNow(row.id)
    for (const file of result.results || []) {
      showDualExportResult({
        jsonPath: file.jsonPath, xlsxPath: file.path, gdriveStatus: file.gdriveStatus,
        localStatus: file.error, prefix: file.marketLabel || file.market
      })
    }
  } catch (e) {
    ElMessage.error(apiErrorMessage(e, '立即匯出失敗，請確認目錄與權限'))
  } finally {
    runningScheduleId.value = null
    loadSchedule().catch(() => {})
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
    || (isGdrive ? (schedule.gdriveRemote || 'GDriveOutput') + ':' : (schedule.baseDir || '/home/steven'))
  const parts = [dirPicker.picked, (dirPicker.newSub || '').trim()].filter(Boolean)
  const joined = parts.join('/')
  if (!joined) return base
  return isGdrive ? base + joined : base + '/' + joined
})

/** 把後端回的 Drive 欄位寫回本地狀態（讀取一律不驗證，不合法值也照顯示供使用者修正）。 */
function applyGdrive(s) {
  schedule.gdriveEnabled = !!s.gdriveEnabled
  schedule.gdriveSubpath = s.gdriveSubpath || ''
  schedule.gdriveRemote = s.gdriveRemote || ''
  schedule.gdriveLastRunAt = s.gdriveLastRunAt || null
  schedule.gdriveLastStatus = s.gdriveLastStatus || ''
}

function openDirPicker(mode = 'local') {
  dirPicker.mode = mode
  dirPicker.picked = (mode === 'gdrive' ? schedule.gdriveSubpath : schedule.outputSubpath) || ''
  dirPicker.newSub = ''
  dirPicker.baseDir = ''         // 兩種 mode 的基底不同，重開時一律重新取
  dirPicker.error = ''
  dirPicker.treeKey++            // 強制 el-tree 重新懶載入 root
  dirPicker.visible = true
}

// el-tree 懶載入：level 0 以家目錄為單一 root；其餘列該節點子目錄
async function loadDirNode(node, resolve) {
  const browse = dirPicker.mode === 'gdrive'
    ? bffApi.gdpTwse.browseGdriveExportDir
    : bffApi.gdpTwse.browseExportDir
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
    // Drive 端失敗要顯示原因（remote 未設定／授權失效）；空樹會被誤讀為「Drive 裡沒有資料夾」
    if (dirPicker.mode === 'gdrive') {
      dirPicker.error = e?.response?.data?.detail || e?.message || 'Google Drive 資料夾讀取失敗'
    }
    resolve([])
  }
}

const onDirNodeClick = (data) => { dirPicker.picked = data.path || '' }

function confirmDirPick() {
  let p = dirPicker.picked || ''
  const sub = (dirPicker.newSub || '').trim().replace(/^\/+|\/+$/g, '')
  if (sub) p = p ? `${p}/${sub}` : sub
  if (dirPicker.mode === 'gdrive') schedule.gdriveSubpath = p
  else schedule.outputSubpath = p
  dirPicker.visible = false
}

async function onRefresh() {
  refreshing.value = true
  try {
    const r = await bffApi.gdpTwse.refresh(40)
    const g = r.gdp?.upserted ?? 0
    const j = r.japan?.upserted ?? 0
    const k = r.korea?.upserted ?? 0
    ElMessage.success(`GDP 回補完成：台灣 ${g} 筆、日本 ${j} 筆、韓國 ${k} 筆`)
    await fetchData()
  } catch {} finally {
    refreshing.value = false
  }
}

async function onRefreshDaily() {
  dailyRefreshing.value = true
  try {
    const r = await bffApi.gdpTwse.refreshIndexDaily(market.value, 10)
    ElMessage.success(`${marketLabel.value}日線回補完成：${r.upserted ?? 0} 筆（${r.from} ~ ${r.to}）`)
    await fetchDailyData()
  } catch {} finally {
    dailyRefreshing.value = false
  }
}

// 區間 → dataZoom start/end（百分比，以陣列末端對齊）
const RANGE_TRADING_DAYS = {
  '1m': 21, '3m': 63, '6m': 125, '1y': 250, '2y': 500, '5y': 1250, '10y': 2500
}
const dailyZoomRange = computed(() => {
  const total = dailyDates.value.length
  if (total === 0) return { start: 0, end: 100 }
  const want = RANGE_TRADING_DAYS[dailyRange.value] ?? 250
  const startIdx = Math.max(0, total - want)
  return { start: (startIdx / total) * 100, end: 100 }
})

// 目前實際可視窗（手動拖曳優先，否則跟隨區間按鈕；當日模式恆為整段）— 最高/最低標記依此計算
const effectiveDailyZoom = computed(() =>
  isIntraday.value ? { start: 0, end: 100 } : (dailyZoomPct.value ?? dailyZoomRange.value))

// 使用者拖曳 dataZoom 後，讀回圖表目前 start/end%，讓最高/最低標記跟著可視區間更新
function onDailyZoom() {
  const opt = dailyChartRef.value?.getOption?.()
  const dz = opt?.dataZoom?.[0]
  if (!dz || dz.start == null || dz.end == null) return
  const cur = dailyZoomPct.value
  if (cur && Math.abs(cur.start - dz.start) < 1e-6 && Math.abs(cur.end - dz.end) < 1e-6) return
  dailyZoomPct.value = { start: dz.start, end: dz.end }
}

// 成交量柱色依當日收盤 vs 前一交易日收盤決定：紅漲、綠跌、灰平（台股慣例）；序列第一筆無前值 → 平盤灰
function barColorAt(closeData, i) {
  if (i === 0) return '#94a3b8'
  const cur = closeData[i], prev = closeData[i - 1]
  if (cur == null || prev == null) return '#94a3b8'
  if (cur > prev) return '#dc2626'
  if (cur < prev) return '#16a34a'
  return '#94a3b8'
}

// 除 TWSE 外的 code-keyed 指數成交量依整段最大值自動選單位：≥1e8→億股、≥1e4→萬股、其餘原值（Task 288）
function pickVolumeUnit(values) {
  const absVals = values.filter(v => v != null).map(v => Math.abs(Number(v)))
  const maxV = absVals.length ? Math.max(...absVals) : 0
  if (maxV >= 1e8) return { divisor: 1e8, label: '億股' }
  if (maxV >= 1e4) return { divisor: 1e4, label: '萬股' }
  return { divisor: 1, label: '股' }
}

const VOLUME_FALLBACK_LEGEND = '本指數無成交量資料'

const dailyChartOption = computed(() => {
  const intraday = isIntraday.value
  // 當日模式：x 軸為分時 HH:mm、收盤＝分時 closes、週/月/季/年線改畫水平參考線（取日線最新 MA 值，同口徑）
  const xData = intraday ? intradayTimes.value : dailyDates.value
  const closeData = intraday ? intradayCloses.value : dailyCloses.value
  const ma5Data = intraday ? xData.map(() => lastOf(dailyMa5.value)) : dailyMa5.value
  const ma20Data = intraday ? xData.map(() => lastOf(dailyMa20.value)) : dailyMa20.value
  const ma60Data = intraday ? xData.map(() => lastOf(dailyMa60.value)) : dailyMa60.value
  const ma240Data = intraday ? xData.map(() => lastOf(dailyMa240.value)) : dailyMa240.value
  const ez = effectiveDailyZoom.value
  const zoomStart = intraday ? 0 : ez.start
  const zoomEnd = intraday ? 100 : ez.end

  // 「當日」模式（分時 API 無逐格成交量）或本指數整段無量（如費城半導體 SOX）都不畫成交量子圖（Task 288）
  const tw = market.value === 'TWSE'
  const showVolume = !intraday && dailyHasVolume.value
  const volumeSeriesName = tw ? '成交金額' : '成交量'
  const overseasUnit = tw ? null : pickVolumeUnit(dailyVolumes.value)
  const volumeUnitLabel = tw ? '億元' : overseasUnit.label
  const volumeDivisor = tw ? 1e8 : overseasUnit.divisor
  const volumeRaw = tw ? dailyTurnovers.value : dailyVolumes.value
  // 單日 0 或 null → 該柱留空（null），不得給 0（0 會畫成貼底的實心柱，看起來像「當天有成交但量極小」）
  const volumeDisplay = volumeRaw.map(v => (v == null || Number(v) === 0) ? null : Number(v) / volumeDivisor)
  const volumeBarData = volumeDisplay.map((v, i) => ({
    value: v,
    itemStyle: { color: barColorAt(closeData, i) }
  }))

  const dataZoom = showVolume
    ? [
        { type: 'inside', xAxisIndex: [0, 1], start: zoomStart, end: zoomEnd },
        { type: 'slider', xAxisIndex: [0, 1], start: zoomStart, end: zoomEnd, height: 20, bottom: 10 }
      ]
    : [
        { type: 'inside', start: zoomStart, end: zoomEnd },
        { type: 'slider', start: zoomStart, end: zoomEnd, height: 20, bottom: 10 }
      ]
  // 最高 / 最低點：只在目前可視區間內找（資料為完整 10 年、區間按鈕只調縮放，不可用 ECharts 原生 max/min）
  let markData = []
  const totalPts = closeData.length
  if (totalPts > 0) {
    const loIdx = Math.max(0, Math.floor((ez.start / 100) * (totalPts - 1)))
    const hiIdx = Math.min(totalPts - 1, Math.ceil((ez.end / 100) * (totalPts - 1)))
    markData = maxMinMarkPoints(closeData, xData, loIdx, hiIdx)
  }
  // 當日模式 Y 軸鎖定「當日價格區間」(+10% padding)，避免被遠離當日價位的均線水平線撐平走勢；
  // 日線模式維持 scale:true。均線水平線落在區間外時由 series clip 自動裁切，數值仍保留在 legend。
  let priceYAxis = { type: 'value', name: '收盤點位', gridIndex: 0, scale: true, axisLabel: { formatter: v => v.toLocaleString() } }
  if (intraday) {
    const vals = closeData.filter(v => v != null)
    if (vals.length) {
      const lo = Math.min(...vals), hi = Math.max(...vals)
      const pad = (hi - lo) * 0.1 || hi * 0.001 || 1
      priceYAxis = {
        type: 'value', name: '收盤點位', gridIndex: 0,
        min: lo - pad, max: hi + pad,
        axisLabel: { formatter: v => v.toLocaleString() }
      }
    }
  }

  const grid = showVolume
    ? [
        { left: 70, right: 30, top: 70, bottom: 150 },      // 上：價格
        { left: 70, right: 30, height: 70, bottom: 60 }     // 下：成交量
      ]
    : { left: 70, right: 30, top: 70, bottom: 60 }

  const xAxis = showVolume
    ? [
        // ⚠️ 日期標籤畫在「下圖」，上圖關掉：兩個 pane 上下相疊，標籤只能放在整體最底部；
        //    若放上圖，會畫在兩個 pane 中間的夾縫裡，真正在最下方的成交量 pane 反而沒有日期可對照。
        { gridIndex: 0, type: 'category', data: xData, axisLabel: { show: false }, axisLine: { onZero: false } },
        { gridIndex: 1, type: 'category', data: xData, axisLabel: { fontSize: 11, hideOverlap: true } }
      ]
    : { type: 'category', data: xData, axisLabel: { fontSize: 11 } }

  const yAxis = showVolume
    ? [
        priceYAxis,
        {
          type: 'value', gridIndex: 1, scale: true,
          name: tw ? '成交金額（億元）' : `成交量（${volumeUnitLabel}）`,
          axisLabel: { formatter: v => v.toLocaleString() }
        }
      ]
    : priceYAxis

  const legendData = ['收盤', '週線 (MA5)', '月線 (MA20)', '季線 (MA60)', '年線 (MA240)']
  // 「當日」模式維持既有四項，不加成交量相關 legend 項；日線模式依 hasVolume 加「成交金額/成交量」或無成交量提示
  if (!intraday) legendData.push(dailyHasVolume.value ? volumeSeriesName : VOLUME_FALLBACK_LEGEND)

  return {
    tooltip: {
      trigger: 'axis',
      // 雙 grid 下讓十字準星貫穿上下兩圖、tooltip 同時彙整兩圖 series（單 grid 時 link 為 no-op，不影響現況）；
      // 比照同 repo 既有雙 grid 先例 StockAnalysisDialog.vue:748
      axisPointer: { type: 'cross', link: [{ xAxisIndex: 'all' }] },
      formatter: params => {
        if (!params || params.length === 0) return ''
        let s = `<strong>${params[0].axisValue}</strong><br/>`
        params.forEach(p => {
          if (p.seriesName === volumeSeriesName) {
            const idx = p.dataIndex
            if (tw) {
              const turnoverRaw = dailyTurnovers.value[idx]
              const volRaw = dailyVolumes.value[idx]
              const turnoverText = turnoverRaw == null ? '-'
                : `${(Number(turnoverRaw) / 1e8).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })} 億元`
              const volText = volRaw == null ? '-'
                : `${(Number(volRaw) / 1e8).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })} 億股`
              s += `${p.marker}成交金額: ${turnoverText}<br/>`
              s += `成交量: ${volText}<br/>`
            } else {
              const volRaw = dailyVolumes.value[idx]
              const volText = volRaw == null ? '-'
                : `${(Number(volRaw) / volumeDivisor).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })} ${volumeUnitLabel}`
              s += `${p.marker}成交量: ${volText}<br/>`
            }
            return
          }
          const v = p.value
          const txt = v == null ? '-' : Number(v).toLocaleString(undefined, {
            minimumFractionDigits: 2, maximumFractionDigits: 2
          })
          s += `${p.marker}${p.seriesName}: ${txt}<br/>`
        })
        return s
      }
    },
    legend: {
      data: legendData,
      top: 0,
      itemGap: 30,
      textStyle: { lineHeight: 18 },
      formatter: name => {
        if (name === VOLUME_FALLBACK_LEGEND) return name
        if (name === volumeSeriesName) {
          let v = null
          for (let i = volumeDisplay.length - 1; i >= 0; i--) {
            if (volumeDisplay[i] != null) { v = volumeDisplay[i]; break }
          }
          if (v == null) return `${name}\n-`
          return `${name}\n${v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })} ${volumeUnitLabel}`
        }
        const map = {
          '收盤': closeData,
          '週線 (MA5)': ma5Data,
          '月線 (MA20)': ma20Data,
          '季線 (MA60)': ma60Data,
          '年線 (MA240)': ma240Data
        }
        const arr = map[name] ?? []
        let v = null
        for (let i = arr.length - 1; i >= 0; i--) {
          if (arr[i] != null) { v = arr[i]; break }
        }
        if (v == null) return `${name}\n-`
        return `${name}\n${Number(v).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
      }
    },
    grid,
    xAxis,
    yAxis,
    dataZoom,
    series: [
      {
        name: '收盤',
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        data: closeData,
        showSymbol: false,
        sampling: 'lttb',
        lineStyle: { width: 1.5, color: '#1f2937' },
        itemStyle: { color: '#1f2937' },
        markPoint: {
          symbol: 'circle',
          symbolSize: 9,
          data: markData,
          // 第一行「最高/最低 + 點位」、第二行日期（當日模式為時間）；色塊（紅/綠底白字）置於 pin 外，位置由各點自適應避邊
          label: {
            show: true,
            color: '#fff',
            fontSize: 11,
            fontWeight: 'bold',
            lineHeight: 15,
            align: 'center',
            padding: [3, 6],
            borderRadius: 4,
            distance: 7,
            formatter: p => `${p.name} ${p.value}\n${p.data.xlabel}`
          }
        }
      },
      {
        name: '週線 (MA5)',
        type: 'line',
        data: ma5Data,
        showSymbol: false,
        smooth: !intraday,
        lineStyle: { width: 1.5, color: '#8b5cf6', type: intraday ? 'dashed' : 'solid' },
        itemStyle: { color: '#8b5cf6' }
      },
      {
        name: '月線 (MA20)',
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        data: ma20Data,
        showSymbol: false,
        smooth: !intraday,
        lineStyle: { width: 1.5, color: '#f59e0b', type: intraday ? 'dashed' : 'solid' },
        itemStyle: { color: '#f59e0b' }
      },
      {
        name: '季線 (MA60)',
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        data: ma60Data,
        showSymbol: false,
        smooth: !intraday,
        lineStyle: { width: 1.5, color: '#10b981', type: intraday ? 'dashed' : 'solid' },
        itemStyle: { color: '#10b981' }
      },
      {
        name: '年線 (MA240)',
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        data: ma240Data,
        showSymbol: false,
        smooth: !intraday,
        lineStyle: { width: 1.5, color: '#3b82f6', type: intraday ? 'dashed' : 'solid' },
        itemStyle: { color: '#3b82f6' }
      },
      ...(showVolume ? [{
        name: volumeSeriesName,
        type: 'bar',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: volumeBarData,
        barMaxWidth: 8,
        large: true,
        largeThreshold: 600
      }] : [])
    ]
  }
})

// 成長率改用 IMF NGDP_RPCH（實質 GDP 成長率，twGrowth），不再以人均 GDP（USD）相減推算
// ——USD 相減會被匯率波動扭曲（如 2022 台幣貶值會被算成負成長，但實質仍為 +2.7%）

const compareChartOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    axisPointer: { type: 'shadow' },
    formatter: params => {
      const year = params[0]?.axisValue
      let s = `<strong>${year}</strong><br/>`
      params.forEach(p => {
        const v = p.value
        const isGrowth = p.seriesName.includes('成長率')
        const txt = v == null ? '-'
          : isGrowth ? `${Number(v).toFixed(2)}%`
          : `US$ ${Number(v).toLocaleString()}`
        s += `${p.marker}${p.seriesName}: ${txt}<br/>`
      })
      return s
    }
  },
  legend: { data: ['台灣 GDP', '日本 GDP', '韓國 GDP', '台灣成長率', '日本成長率', '韓國成長率'], top: 0 },
  grid: { left: 70, right: 70, top: 50, bottom: 60 },
  xAxis: {
    type: 'category',
    data: years.value,
    axisLabel: { rotate: 30, fontSize: 11 }
  },
  yAxis: [
    {
      type: 'value',
      name: '人均 GDP (USD)',
      position: 'left',
      axisLine: { show: true, lineStyle: { color: '#3b82f6' } },
      axisLabel: { formatter: v => v.toLocaleString() }
    },
    {
      type: 'value',
      name: '年增率 (%)',
      position: 'right',
      axisLine: { show: true, lineStyle: { color: '#64748b' } },
      axisLabel: { formatter: v => `${v}%` }
    }
  ],
  dataZoom: [
    { type: 'inside', start: 0, end: 100 },
    { type: 'slider', start: 0, end: 100, height: 20, bottom: 10 }
  ],
  series: [
    {
      name: '台灣成長率',
      type: 'bar',
      yAxisIndex: 1,
      data: twGrowth.value,
      itemStyle: { color: 'rgba(59,130,246,0.55)' },
      barGap: 0
    },
    {
      name: '日本成長率',
      type: 'bar',
      yAxisIndex: 1,
      data: jpGrowth.value,
      itemStyle: { color: 'rgba(34,197,94,0.5)' }
    },
    {
      name: '韓國成長率',
      type: 'bar',
      yAxisIndex: 1,
      data: krGrowth.value,
      itemStyle: { color: 'rgba(239,68,68,0.55)' }
    },
    {
      name: '台灣 GDP',
      type: 'line',
      yAxisIndex: 0,
      data: gdp.value,
      smooth: true,
      symbol: 'circle',
      symbolSize: 6,
      lineStyle: { width: 2.5, color: '#1d4ed8' },
      itemStyle: { color: '#1d4ed8' },
      z: 5
    },
    {
      name: '日本 GDP',
      type: 'line',
      yAxisIndex: 0,
      data: japanGdp.value,
      smooth: true,
      symbol: 'circle',
      symbolSize: 6,
      lineStyle: { width: 2.5, color: '#15803d' },
      itemStyle: { color: '#15803d' },
      z: 5
    },
    {
      name: '韓國 GDP',
      type: 'line',
      yAxisIndex: 0,
      data: koreaGdp.value,
      smooth: true,
      symbol: 'circle',
      symbolSize: 6,
      lineStyle: { width: 2.5, color: '#b91c1c' },
      itemStyle: { color: '#b91c1c' },
      z: 5
    }
  ]
}))
</script>

<style scoped>
.section-title { font-size: 15px; font-weight: 600; }
.gdp-compare-toggle { cursor: pointer; color: #94a3b8; font-size: 16px; }
.gdp-compare-toggle:hover { color: #475569; }
.gdp-compare-toggle-label { font-size: 13px; color: #94a3b8; }
.dialog-note { font-size: 12px; color: #64748b; line-height: 1.6; }
.schedule-form { margin-bottom: 4px; }
.schedule-hint { font-size: 12px; color: #94a3b8; line-height: 1.6; }
.schedule-hint code { background: #f1f5f9; color: #475569; padding: 1px 5px; border-radius: 4px; font-size: 11px; }
.schedule-status { margin-top: 8px; font-size: 12px; color: #64748b; }
.dir-picker-path { font-size: 13px; color: #475569; margin-bottom: 10px; }
.dir-picker-path code { background: #f1f5f9; color: #0f172a; padding: 2px 6px; border-radius: 4px; word-break: break-all; }
.dir-tree { max-height: 340px; overflow: auto; border: 1px solid #e2e8f0; border-radius: 6px; padding: 6px; }
.dir-new-sub { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.dir-new-sub .dns-label { font-size: 13px; color: #475569; white-space: nowrap; }
</style>
