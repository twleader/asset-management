/** live-assets 各券商列只有現股市值。合併列含出借時，按總持有股數放大。 */
export function heldLiveValue(row, liveStocks) {
  if (!Array.isArray(liveStocks)) return null
  const values = liveStocks.filter(x => x.market === row.market && x.stockCode === row.stockCode && x.liveValue != null)
  if (!values.length) return null
  const cash = values.reduce((sum, x) => sum + Number(x.liveValue), 0)
  const cashShares = Number(row.cashShares ?? 0)
  return cashShares > 0 ? cash * Number(row.shares) / cashShares : cash
}

/** 仍有須補計的出借部位未併入持股列時，回傳含出借的快照市值供註記，否則為 null。 */
export function unmergedLentTotal(payload) {
  const merged = new Set((payload?.mergedStocks ?? []).filter(row => row.lentShares > 0).map(row => row.stockCode))
  const pending = (payload?.lentHoldings?.displayPositions ?? [])
    .some(row => !row.cashIncluded && !merged.has(row.stockCode))
  return pending ? payload.lentAdjustment?.twStockValue ?? null : null
}
