import test from 'node:test'
import assert from 'node:assert/strict'
import { heldLiveValue, lentPart, unmergedLentTotal } from './lentHoldings.js'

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

test('出借成本採該券商均價，市值待確認或成本未知時不計入', () => {
  const position = { lentShares: 5000, brokerCashShares: 5000, estimatedValue: 257000 }
  const base = { brokerCost: 244300, dividend: 100, cashShares: 10000 }
  assert.deepEqual(lentPart(position, base), { shares: 5000, value: 257000, cost: 244300, dividend: 50 })
  assert.equal(lentPart({ ...position, estimatedValue: null }, base), null)
  assert.equal(lentPart(position, { ...base, brokerCost: 0 }), null)
  assert.equal(lentPart({ ...position, brokerCashShares: 0 }, base), null)
  assert.equal(lentPart(undefined, base), null)
})
