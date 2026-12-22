import { ref, shallowRef, watch } from 'vue'
import { createTrailingRefresh } from './livePrices.js'

const empty = warning => ({ positions: [], standalone: [], totalValue: 0, warnings: warning ? [warning] : [] })
const unavailable = '出借資料暫時無法取得，台股現值與總資產未計入出借部位。'

// 輸入框在失焦時才寫回 shares。輸入途中不將舊股數當成已完成的草稿。
function brokerDraft({ brokerId, shares, sharesStr }) {
  const entered = sharesStr?.trim().replaceAll(',', '')
  return { brokerId: brokerId ?? null, shares: entered && Number(entered) === shares ? shares : null }
}

export function useSnapshotFormLentPreview({
  panel, date, stocks, cashTotal, costTotal, dividendTotal, stockValue, stockDividend, brokerCost, request
}) {
  const twLending = shallowRef(empty())
  const lendingPending = ref(false)

  // 持股、成本、配息或快照變動時立即丟棄舊結果。只傳出借標的的券商草稿，保留重複列交由 BFF 核對。
  watch(() => {
    const envelope = panel()
    if (envelope?.warnings?.includes('LENT_HOLDINGS_UNAVAILABLE')) return { warning: unavailable }
    const data = envelope?.data
    if (!data?.lentPositions?.length) return null
    if (!date()) return { warning: '請確認日期，暫不計入出借部位。' }
    const codes = new Set(data.lentPositions.map(item => item.stockCode))
    const groups = stocks.value.filter(row => codes.has(row.stockCode)).map(row => ({
      row, stockCode: row.stockCode, brokerRows: row.brokerRows.map(br => ({ ...brokerDraft(br), cost: brokerCost(br) }))
    }))
    // 合計會隨股價重算，在此讀取會讓每筆報價都清掉預覽。只追蹤全部持股的成本與配息來源，合計由內層讀取。
    for (const row of stocks.value) void [row.storedEstimatedDividend, row.dividendRate, row.brokerRows.map(brokerCost)]
    return { id: envelope.snapshotId, snapshotVersion: data.snapshotVersion, snapshotDate: date(),
      twStockCount: stocks.value.length, groups }
  }, (draft, _, onCleanup) => {
    twLending.value = empty(draft?.warning)
    lendingPending.value = false
    if (!draft || draft.warning) return

    const { id, groups, ...context } = draft
    const controller = new AbortController()
    const { signal } = controller
    let latest
    // 每次最多一筆在途。連續 SSE 保留上次完整預覽，完成後再送最新價格，避免一直重設計時器。
    const refresh = createTrailingRefresh(async () => {
      const sent = latest
      try {
        const preview = await request(id, sent, { signal })
        if (!signal.aborted) twLending.value = preview
      } catch {
        if (!signal.aborted) twLending.value = empty(unavailable)
      } finally {
        if (!signal.aborted) lendingPending.value = sent !== latest
      }
    }, { delay: 120, interval: 600 })

    const stop = watch([cashTotal, costTotal, dividendTotal,
      ...groups.map(({ row }) => () => stockValue(row))], ([twCashValue, twCashCost, twCashDividend, ...prices]) => {
      latest = { ...context, twCashValue, twCashCost, twCashDividend,
        groups: groups.map(({ row, stockCode, brokerRows }, index) =>
        ({ stockCode, brokerRows, cashValue: prices[index], dividend: stockDividend(row) })) }
      lendingPending.value = true
      refresh.request()
    }, { immediate: true })
    onCleanup(() => {
      controller.abort()
      refresh.dispose()
      stop()
    })
  }, { flush: 'sync', immediate: true })

  return { twLending, lendingPending }
}
