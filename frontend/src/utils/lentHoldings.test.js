import test from 'node:test'
import assert from 'node:assert/strict'
import { heldLiveValue, unmergedLentTotal } from './lentHoldings.js'

const row = { market: '台股', stockCode: '00001B', shares: 10000, cashShares: 5000, lentShares: 5000 }
const live = [
  { market: '台股', stockCode: '00001B', liveValue: 157000 },
  { market: '台股', stockCode: '00001B', liveValue: 100000 },
  { market: '美股', stockCode: '00001B', liveValue: 9 }
]

test('即時現股市值按總持有放大一次，一般列維持現股合計，缺值回 null', () => {
  assert.equal(heldLiveValue(row, live), 514000)
  assert.equal(heldLiveValue({ market: '台股', stockCode: '00001B', shares: 5000 }, live), 257000)
  assert.equal(heldLiveValue(row, [{ ...live[0], liveValue: null }]), null)
  assert.equal(heldLiveValue(row, undefined), null)
})

test('僅在有出借部位未併入持股列時回傳快照市值', () => {
  const payload = { mergedStocks: [row], lentHoldings: { displayPositions: [{ stockCode: '00001B' }] },
    lentAdjustment: { twStockValue: 600 } }
  assert.equal(unmergedLentTotal(payload), null)
  assert.equal(unmergedLentTotal({ ...payload, mergedStocks: [{ ...row, lentShares: undefined }] }), 600)
  assert.equal(unmergedLentTotal(null), null)
})

test('出借仍全數含於現股時不視為未併入，混有未併入部位時仍需註記', () => {
  const included = { stockCode: '00002B', cashIncluded: true }
  const payload = { mergedStocks: [], lentHoldings: { displayPositions: [included] }, lentAdjustment: { twStockValue: 600 } }
  assert.equal(unmergedLentTotal(payload), null)
  payload.lentHoldings.displayPositions.push({ stockCode: '00002B', cashIncluded: false })
  assert.equal(unmergedLentTotal(payload), 600)
})
