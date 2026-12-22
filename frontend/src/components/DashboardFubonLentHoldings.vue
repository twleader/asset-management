<template>
  <section class="lent-holdings" aria-labelledby="lent-holdings-title">
    <div class="lent-header">
      <h3 id="lent-holdings-title">出借部位</h3>
      <el-button v-if="data.editable" size="small" plain type="primary" @click="openForm()">
        登錄出借餘額
      </el-button>
    </div>
    <el-table v-if="positions.length" :data="positions" size="small" :row-key="positionKey">
      <el-table-column label="券商" min-width="110">
        <template #default="{ row }">{{ row.brokerName ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="股票" min-width="170">
        <template #default="{ row }">{{ row.stockCode }} {{ row.stockName }}</template>
      </el-table-column>
      <el-table-column label="券商現股" width="105" align="right">
        <template #default="{ row }">{{ shares(row.currentCashShares) }}</template>
      </el-table-column>
      <el-table-column label="已登錄出借" width="110" align="right">
        <template #default="{ row }">{{ shares(row.lentShares) }}</template>
      </el-table-column>
      <el-table-column label="該券商合計持有" width="135" align="right">
        <template #default="{ row }">{{ shares(row.combinedShares) }}</template>
      </el-table-column>
      <el-table-column label="全券商合計持有" width="135" align="right">
        <template #default="{ row }">{{ shares(row.totalHeldShares) }}</template>
      </el-table-column>
      <el-table-column label="出借市值" width="115" align="right">
        <template #default="{ row }">
          {{ row.cashIncluded ? '已含於現股' : row.estimatedValue == null ? '—' : money(row.estimatedValue) }}
        </template>
      </el-table-column>
      <el-table-column label="核對狀態" min-width="170">
        <template #default="{ row }">
          <div v-if="row.requiresReconfirmation" class="lent-warning">
            現股變動，待重新核對（原 {{ shares(row.referenceCashShares) }} 股）
          </div>
          <div v-else-if="row.canCombine === false" class="lent-warning">持股資料待核對，市值分開列示</div>
          <div v-else-if="row.estimatedValue == null && !row.cashIncluded" class="lent-warning">收盤價待確認</div>
          <div v-else>已核對</div>
          <div v-if="!row.requiresReconfirmation && row.undeductedShares > 0" class="lent-date">
            其中 {{ shares(row.undeductedShares) }} 股尚未從現股扣除
          </div>
          <div v-if="row.confirmedAt" class="lent-date">{{ confirmedAt(row.confirmedAt) }}</div>
        </template>
      </el-table-column>
      <el-table-column v-if="data.editable" label="操作" width="86" align="right">
        <template #default="{ row }">
          <el-button v-if="canUpdate(row)" size="small" link type="primary" @click="openForm(row)">更新</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p v-else class="lent-date">尚無出借餘額紀錄</p>

    <el-dialog
      v-model="visible"
      title="登錄未還出借餘額"
      width="min(480px, 92vw)"
      :close-on-click-modal="!saving"
      :close-on-press-escape="!saving"
      :show-close="!saving">
      <el-form label-position="top" @submit.prevent="save">
        <el-form-item label="券商">
          <el-select v-model="brokerId" :disabled="saving || editingExisting" placeholder="選擇券商"
            style="width:100%" @change="resetBroker">
            <el-option v-for="item in brokers" :key="item.id" :value="item.id" :label="item.displayName" />
          </el-select>
        </el-form-item>
        <el-form-item label="台股代號">
          <el-select
            v-model="stockCode"
            filterable
            allow-create
            default-first-option
            :disabled="saving || editingExisting || brokerId == null"
            placeholder="選擇或輸入台股代號"
            style="width:100%"
            @change="resetAmount">
            <el-option v-for="item in choices" :key="item.stockCode"
              :value="item.stockCode" :label="`${item.stockCode} ${item.stockName ?? ''}`.trim()" />
          </el-select>
        </el-form-item>
        <el-form-item label="未還出借總股數">
          <el-input-number v-model="lentShares" :min="0" :max="9999999999" :precision="0" :step="1"
            :disabled="saving" controls-position="right" aria-label="未還出借總股數" />
          <div class="lent-date">請填寫券商借券餘額所列的未還股數。全部還券後填 0。</div>
        </el-form-item>
        <el-form-item label="其中尚未從現股扣除">
          <el-input-number v-model="undeductedShares" :min="0" :max="9999999999" :precision="0" :step="1"
            :disabled="saving" controls-position="right" aria-label="其中尚未從現股扣除" />
          <el-button class="lent-all" :disabled="saving || !lentShares || lentShares > referenceCashShares"
            @click="undeductedShares = lentShares">全部尚未扣除</el-button>
          <div class="lent-date">庫存仍包含已借出的股數時填寫，現股扣除後系統會自動改算。</div>
          <div v-if="undeductedShares > undeductedLimit" class="lent-warning">
            不可大於出借股數或券商現股，最多 {{ shares(undeductedLimit) }} 股
          </div>
        </el-form-item>
        <div v-if="stockCode" class="lent-reference">
          <div>核對基準為{{ brokerName }}現股 {{ shares(referenceCashShares) }} 股</div>
          <div v-if="preview">
            儲存後：現股 {{ shares(referenceCashShares) }}、出借 {{ shares(lentShares) }}、尚未扣除
            {{ shares(undeductedShares) }}，{{ brokerName }}合計
            <span role="status">{{ preview.pending ? '計算中…' : preview.failed ? '暫時無法試算' : `${shares(preview.combinedShares)} 股` }}</span>
          </div>
          <div v-if="usesSnapshotCash" class="lent-date">此券商現股以資產快照填寫的股數為準</div>
        </div>
        <el-alert v-if="errorMessage" :title="errorMessage" type="warning" :closable="false" show-icon />
        <div class="lent-actions">
          <el-button :disabled="saving" @click="visible = false">取消</el-button>
          <el-button native-type="submit" type="primary" :loading="saving" :disabled="!canSave">
            儲存確認
          </el-button>
        </div>
      </el-form>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, onUnmounted, ref } from 'vue'
import { apiErrorMessage, bffApi } from '@/api'
import { useLentSharesPreview } from '@/utils/lentSharesPreview'

const props = defineProps({
  snapshotId: { type: [Number, String], required: true },
  data: { type: Object, required: true }
})
const emit = defineEmits(['refresh'])
const visible = ref(false)
const editingExisting = ref(false)
const saving = ref(false)
const errorMessage = ref('')
const brokerId = ref(null)
const stockCode = ref('')
const lentShares = ref(null)
const undeductedShares = ref(0)
// Keep the original reference while the dialog is open. A background refresh
// must not silently accept an updated inventory/version on the owner's behalf.
const confirmation = ref(null)
let active = true
let conflictRequest = null
onUnmounted(() => {
  active = false
  conflictRequest?.abort()
})

const positions = computed(() => props.data.displayPositions ?? [])
const positionKey = row => `${row.brokerId}_${row.stockCode}`
const canUpdate = row => (props.data.brokers ?? []).some(broker => broker.id === row.brokerId)
const brokers = computed(() => confirmation.value?.brokers ?? [])
const brokerName = computed(() => brokers.value.find(broker => broker.id === brokerId.value)?.displayName ?? '')
const choices = computed(() => (confirmation.value?.confirmationChoices ?? []).filter(row => row.brokerId === brokerId.value))
const selectedChoice = computed(() => choices.value.find(row => row.stockCode === stockCode.value))
const referenceCashShares = computed(() => Number(selectedChoice.value?.currentCashShares ?? 0))
const undeductedLimit = computed(() => Math.min(lentShares.value ?? 0, referenceCashShares.value))
const validShares = value => Number.isSafeInteger(value) && value >= 0 && value <= 9999999999
const validAmounts = computed(() => validShares(lentShares.value) && validShares(undeductedShares.value)
  && undeductedShares.value <= undeductedLimit.value)
const preview = useLentSharesPreview(() => visible.value && confirmation.value && brokerName.value && stockCode.value
  && validAmounts.value ? { currentCashShares: referenceCashShares.value, lentShares: lentShares.value,
    undeductedShares: undeductedShares.value } : null,
(draft, options) => bffApi.dashboard.previewFubonLentHolding(props.snapshotId, draft, options))
// 僅富邦現股由系統自動同步，其他券商沿用資產快照填寫值。
const usesSnapshotCash = computed(() => !editingExisting.value && brokerName.value !== '' && !brokerName.value.includes('富邦'))
const canSave = computed(() => props.data.editable && confirmation.value?.editable === true && brokerName.value !== ''
  && /^[A-Z0-9]{1,20}$/.test(stockCode.value) && validAmounts.value && !saving.value)

const shares = value => value == null ? '—' : Number(value).toLocaleString('zh-TW')
const money = value => `$${Number(value).toLocaleString('zh-TW', { maximumFractionDigits: 0 })}`
const confirmedAt = value => new Date(value).toLocaleString('zh-TW', { timeZone: 'Asia/Taipei' })

function openForm(row) {
  confirmation.value = props.data
  editingExisting.value = Boolean(row)
  brokerId.value = row?.brokerId ?? null
  stockCode.value = row?.stockCode ?? ''
  loadAmounts()
  errorMessage.value = ''
  visible.value = true
}

function loadAmounts() {
  lentShares.value = selectedChoice.value?.lentShares ?? null
  undeductedShares.value = selectedChoice.value?.undeductedShares ?? 0
}

function resetBroker() {
  stockCode.value = ''
  loadAmounts()
  errorMessage.value = ''
}

function resetAmount(value) {
  stockCode.value = value.trim().toUpperCase()
  loadAmounts()
  errorMessage.value = ''
}

async function save() {
  if (!canSave.value) return
  errorMessage.value = ''
  saving.value = true
  try {
    await bffApi.dashboard.updateFubonLentHolding(props.snapshotId, {
      brokerId: brokerId.value,
      stockCode: stockCode.value,
      lentShares: lentShares.value,
      undeductedShares: undeductedShares.value,
      expectedCashShares: referenceCashShares.value,
      expectedRevision: selectedChoice.value?.revision ?? 0
    })
    if (!active) return
    visible.value = false
    emit('refresh')
  } catch (error) {
    if (!active) return
    if (error?.response?.status !== 409) {
      errorMessage.value = apiErrorMessage(error, '出借餘額儲存失敗')
      return
    }

    confirmation.value = null
    const controller = new AbortController()
    conflictRequest = controller
    try {
      const updated = await bffApi.dashboard.fubonLentHoldings(props.snapshotId, { signal: controller.signal })
      if (!active) return
      confirmation.value = updated
      loadAmounts()
      errorMessage.value = updated.editable
        ? '現股庫存或出借紀錄已更新。請依新資料重新核對股數，再儲存確認。'
        : '此快照已成為歷史資料，請從最新快照修改出借餘額。'
    } catch {
      if (active) errorMessage.value = '無法取得最新資料。請關閉視窗並重新登錄。'
    } finally {
      conflictRequest = null
      if (active) emit('refresh')
    }
  } finally {
    if (active) saving.value = false
  }
}
</script>

<style scoped>
.lent-holdings { margin-top: 20px; }
.lent-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.lent-header h3 { margin: 0; font-size: 15px; color: #334155; }
.lent-warning { color: #9a6700; }
.lent-date { color: #64748b; font-size: 12px; }
.lent-reference { color: #475569; margin: 0 0 14px; }
.lent-all { margin-left: 8px; }
.lent-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 18px; }
</style>
