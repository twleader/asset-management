/** live-assets 各券商列只有現股市值。合併列含出借時，按總持有股數放大。 */
export function heldLiveValue(row, liveStocks) {
  if (!Array.isArray(liveStocks)) return null
  const values = liveStocks.filter(x => x.market === row.market && x.stockCode === row.stockCode && x.liveValue != null)
  if (!values.length) return null
  const cash = values.reduce((sum, x) => sum + Number(x.liveValue), 0)
  const cashShares = Number(row.cashShares ?? 0)
  return cashShares > 0 ? cash * Number(row.shares) / cashShares : cash
}

/** 仍有出借部位未併入持股列時，回傳含出借的快照市值供註記，否則為 null。 */
export function unmergedLentTotal(payload) {
  const merged = new Set((payload?.mergedStocks ?? []).filter(row => row.lentShares > 0).map(row => row.stockCode))
  const pending = (payload?.lentHoldings?.displayPositions ?? []).some(row => !merged.has(row.stockCode))
  return pending ? payload.lentAdjustment?.twStockValue ?? null : null
}

/**
 * 出借部位依該券商現股均價推得的成本與配息。brokerCost 為該券商現股成本，
 * dividend、cashShares 為整檔現股合計。市值待確認或成本未知時回傳 null，不計入損益。
 */
export function lentPart(position, { brokerCost, dividend, cashShares }) {
  if (position?.estimatedValue == null || !(position.brokerCashShares > 0) || !(brokerCost > 0) || !(cashShares > 0)) return null
  const shares = Number(position.lentShares)
  return {
    shares,
    value: Number(position.estimatedValue),
    cost: Number((brokerCost * shares / position.brokerCashShares).toFixed(2)),
    dividend: dividend * shares / cashShares
  }
}
