<template>
  <section class="lent-holdings" aria-labelledby="lent-holdings-title">
    <div class="lent-header">
      <h3 id="lent-holdings-title">富邦出借部位</h3>
      <el-button v-if="data.editable" size="small" plain type="primary" @click="openForm()">
        登錄出借餘額
      </el-button>
    </div>
    <el-table v-if="positions.length" :data="positions" size="small" row-key="stockCode">
      <el-table-column label="股票" min-width="170">
        <template #default="{ row }">{{ row.stockCode }} {{ row.stockName }}</template>
      </el-table-column>
      <el-table-column label="富邦現股" width="105" align="right">
        <template #default="{ row }">{{ shares(row.currentCashShares) }}</template>
      </el-table-column>
      <el-table-column label="已登錄出借" width="110" align="right">
        <template #default="{ row }">{{ shares(row.lentShares) }}</template>
      </el-table-column>
      <el-table-column label="富邦合計持有" width="120" align="right">
        <template #default="{ row }">{{ shares(row.combinedShares) }}</template>
      </el-table-column>
      <el-table-column label="全券商合計持有" width="135" align="right">
        <template #default="{ row }">{{ shares(row.totalHeldShares) }}</template>
      </el-table-column>
      <el-table-column label="出借市值" width="115" align="right">
        <template #default="{ row }">
          {{ row.estimatedValue == null ? '—' : money(row.estimatedValue) }}
        </template>
      </el-table-column>
      <el-table-column label="核對狀態" min-width="170">
        <template #default="{ row }">
          <div v-if="row.requiresReconfirmation" class="lent-warning">
            現股變動，待重新核對（原 {{ shares(row.referenceCashShares) }} 股）
          </div>
          <div v-else-if="row.canCombine === false" class="lent-warning">持股資料待核對，市值分開列示</div>
          <div v-else-if="row.estimatedValue == null" class="lent-warning">收盤價待確認</div>
          <div v-else>已核對</div>
          <div v-if="row.confirmedAt" class="lent-date">{{ confirmedAt(row.confirmedAt) }}</div>
        </template>
      </el-table-column>
      <el-table-column v-if="data.editable" label="操作" width="86" align="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openForm(row)">更新</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p v-else class="lent-date">尚無出借餘額紀錄</p>

    <el-dialog
      v-model="visible"
      title="登錄富邦未還券餘額"
      width="min(480px, 92vw)"
      :close-on-click-modal="!saving"
      :close-on-press-escape="!saving"
      :show-close="!saving">
      <el-form label-position="top" @submit.prevent="save">
        <el-form-item label="台股代號">
          <el-select
            v-model="stockCode"
            filterable
            allow-create
            default-first-option
            :disabled="saving || editingExisting"
            placeholder="選擇或輸入台股代號"
            style="width:100%"
            @change="resetAmount">
            <el-option v-for="item in choices" :key="item.stockCode"
              :value="item.stockCode" :label="`${item.stockCode} ${item.stockName ?? ''}`.trim()" />
          </el-select>
        </el-form-item>
        <el-form-item label="未還券股數">
          <el-input-number v-model="lentShares" :min="0" :max="9999999999" :precision="0" :step="1"
            :disabled="saving" controls-position="right" aria-label="未還券股數" />
          <div class="lent-date">請填寫富邦借券餘額所列的未還股數。全部還券後填 0。</div>
        </el-form-item>
        <p v-if="stockCode" class="lent-reference">核對基準為富邦現股 {{ shares(referenceCashShares) }} 股</p>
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

const props = defineProps({
  snapshotId: { type: [Number, String], required: true },
  data: { type: Object, required: true }
})
const emit = defineEmits(['refresh'])
const visible = ref(false)
const editingExisting = ref(false)
const saving = ref(false)
const errorMessage = ref('')
const stockCode = ref('')
const lentShares = ref(null)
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
const choices = computed(() => confirmation.value?.confirmationChoices ?? [])
const selectedChoice = computed(() => choices.value.find(row => row.stockCode === stockCode.value))
const referenceCashShares = computed(() => Number(selectedChoice.value?.currentCashShares ?? 0))
const canSave = computed(() => props.data.editable && confirmation.value?.editable === true
  && /^[A-Z0-9]{1,20}$/.test(stockCode.value) && Number.isSafeInteger(lentShares.value)
  && lentShares.value >= 0 && lentShares.value <= 9999999999 && !saving.value)

const shares = value => value == null ? '—' : Number(value).toLocaleString('zh-TW')
const money = value => `$${Number(value).toLocaleString('zh-TW', { maximumFractionDigits: 0 })}`
const confirmedAt = value => new Date(value).toLocaleString('zh-TW', { timeZone: 'Asia/Taipei' })

function openForm(row) {
  confirmation.value = props.data
  editingExisting.value = Boolean(row)
  stockCode.value = row?.stockCode ?? ''
  lentShares.value = row == null ? null : Number(row.lentShares)
  errorMessage.value = ''
  visible.value = true
}

function resetAmount(value) {
  stockCode.value = value.trim().toUpperCase()
  lentShares.value = selectedChoice.value?.lentShares ?? null
  errorMessage.value = ''
}

async function save() {
  if (!canSave.value) return
  errorMessage.value = ''
  saving.value = true
  try {
    await bffApi.dashboard.updateFubonLentHolding(props.snapshotId, {
      stockCode: stockCode.value,
      lentShares: lentShares.value,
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
      lentShares.value = selectedChoice.value?.lentShares ?? null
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
.lent-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 18px; }
</style>
