import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import * as vue from 'vue'
import { parse, compileScript, compileTemplate } from '@vue/compiler-sfc'
import { createSnapshotFormPanelLoader, panelContext } from './snapshotFormPanelLoader.js'
import { createSnapshotFormReadScope } from './snapshotFormReadScope.js'
import * as quotes from './displayQuote.js'
import * as dates from './localDate.js'
import * as livePrices from './livePrices.js'
import { useSnapshotFormLentPreview } from './snapshotFormLentPreview.js'

// Execute the real SFC setup and compiled render with Vue's actual reactivity.
// Only browser/UI adapters and network boundaries are replaced; no application logic is copied.
const descriptor = parse(readFileSync(new URL('../views/SnapshotFormView.vue', import.meta.url), 'utf8')).descriptor
const script = compileScript(descriptor, { id: 'snapshot-form-test' })
const compiled = script.content.replace(/^import[^\n]*\n/gm, '').replace('export default', 'const component =')
const template = compileTemplate({ source: descriptor.template.content, filename: 'SnapshotFormView.vue',
  id: 'snapshot-form-test', compilerOptions: { bindingMetadata: script.bindings } })
assert.deepEqual(template.errors, [])
const saveButtonTags = [...descriptor.template.content.matchAll(/<el-button\b[^>]*@click="submit"[^>]*>/g)].map(match => match[0])
assert.equal(saveButtonTags.length, 8)
assert.ok(saveButtonTags.every(tag => tag.includes(':disabled="!canSubmit"')))
const aliases = [...template.code.matchAll(/(\w+) as (_\w+)/g)].map(match => [match[2], vue[match[1]]])
const render = new Function(...aliases.map(([name]) => name), template.code
  .replace(/^import[^\n]*\n/gm, '').replace('export function render', 'function render') + '\nreturn render')(...aliases.map(([, value]) => value))
const panels = ['basic', 'deposits', 'stocks', 'funds']
const deferred = () => {
  let resolve, reject
  const promise = new Promise((ok, fail) => { resolve = ok; reject = fail })
  return { promise, resolve, reject }
}
const flush = async () => { for (let i = 0; i < 15; i++) await vue.nextTick() }
const stock = { stockCode: 'TEST', stockName: 'Saved stock', market: '美股', shares: 2, currency: 'USD',
  investmentCost: 100, originalCurrencyValue: 50, currentValue: 4000, dividendRate: 0.02,
  transactionDate: '2026-09-01', transactionExchangeRate: null }
function envelope(panel, id = '7', changes = {}) {
  const { snapshot = {}, ...data } = changes
  return { panel, snapshotId: Number(id), warnings: [], data: {
    snapshot: { id: Number(id), snapshotDate: '2026-09-23', usdExchangeRate: 31.2, notes: '',
      ...(panel === 'basic' ? {} : { [panel]: [] }), ...snapshot },
    snapshotVersion: 'v1', effectiveUsdExchangeRate: 31.2, banks: [], brokers: [], depositTypes: [],
    transitFundTypes: [], fundMasters: [], mergedStocks: [], stockPrices: [], marketStatus: {}, transactionRates: {}, ...data
  } }
}
function harness(t, { id = '7', handlers = {}, panelData = {} } = {}) {
  const route = vue.reactive({ params: id == null ? {} : { id } })
  const hooks = [], timers = new Map(), calls = [], messages = [], navigations = []
  let timerSeq = 0
  const api = {}
  const defaults = { ...Object.fromEntries(panels.map(panel => [`${panel}Panel`, target => envelope(panel, target, panelData[panel])])),
    getLookups: () => ({ banks: [], brokers: [], depositTypes: [], transitFundTypes: [] }), getFunds: () => [],
    exchangeRate: () => ({ midRate: 31.2 }), prices: () => [], realtime: () => ({ marketStatus: {} }),
    lentPreview: () => { throw Error('unexpected preview') }, update: () => ({}), create: () => ({ id: 8 }), listSnapshots: () => [], get: () => ({}) }
  for (const [name, fallback] of Object.entries(defaults)) api[name] = (...args) => {
    calls.push({ name, args })
    return Promise.resolve().then(() => (handlers[name] ?? fallback)(...args))
  }
  const store = vue.reactive({ currentSnapshot: null, fetchSnapshots: async () => handlers.fetchSnapshots?.() })
  const deps = { ...vue, ...quotes, ...dates, ...livePrices, createSnapshotFormPanelLoader, calculatePanelContext: panelContext,
    createSnapshotFormReadScope, useSnapshotFormLentPreview, useRoute: () => route, useRouter: () => ({ replace: path => navigations.push(path) }),
    useAssetStore: () => store, bffApi: { snapshotForm: api },
    livePriceStream: { quotes: () => [], visible: () => false, overlay: quote => quote },
    ElMessage: Object.fromEntries(['error', 'warning', 'success'].map(kind => [kind, message => messages.push({ kind, message })])),
    ElMessageBox: { confirm: async () => {} }, Sortable: { create: () => ({ destroy() {}, option() {} }) },
    ArrowLeft: {}, Plus: {}, Delete: {}, Operation: {}, InfoFilled: {}, TaiwanMap: {}, UsFlag: {}, StockAnalysisDialog: {},
    SnapshotFormPanelState: {}, onMounted() {}, onUnmounted: hook => hooks.push(hook),
    setInterval: callback => { timers.set(++timerSeq, callback); return timerSeq }, clearInterval: key => timers.delete(key) }
  const component = new Function(...Object.keys(deps), compiled + '\nreturn component')(...Object.values(deps))
  const scope = vue.effectScope()
  let view
  scope.run(() => { view = component.setup({}, { expose() {} }) })
  view.formRef.value = { validate: async () => true }
  let closed = false
  const close = () => { if (closed) return; closed = true; hooks.forEach(hook => hook()); scope.stop() }
  t.after(close)
  return { view, route, api, handlers, calls, messages, timers, store, navigations, close,
    render() {
      const oldWarn = console.warn
      console.warn = () => {} // resolveComponent needs a mounted DOM instance; render expressions still execute.
      try { return render(vue.proxyRefs(view), [], {}, vue.proxyRefs(view), {}, {}) } finally { console.warn = oldWarn }
    } }
}

test('real edit SFC renders during independent panel loading and sends exactly four requests', async t => {
  const requests = Object.fromEntries(panels.map(panel => [panel, deferred()]))
  const h = harness(t, { handlers: Object.fromEntries(panels.map(panel => [`${panel}Panel`, () => requests[panel].promise])) })
  assert.doesNotThrow(() => h.render())
  const load = h.view.loadFormData()
  assert.deepEqual(h.calls.map(call => call.name), panels.map(panel => `${panel}Panel`))
  requests.deposits.resolve(envelope('deposits', '7', { snapshot: { deposits: [{ id: 1, currency: 'TWD', amount: 25 }] } }))
  await flush()
  assert.equal(h.view.form.deposits[0].amount, 25)
  assert.equal(h.view.formBlocked.value, true)
  assert.equal(h.view.panelsReady.value, false)
  assert.doesNotThrow(() => h.render())
  panels.filter(panel => panel !== 'deposits').forEach(panel => requests[panel].resolve(envelope(panel)))
  await load
  assert.equal(h.view.formBlocked.value, false)
  assert.equal(h.calls.length, 4)
  assert.equal(h.timers.size, 1)
})

test('initial mapping preserves saved funds/raw legacy deposits and supplements only US transaction FX', async t => {
  const legacy = { id: 42, currency: 'USD', amount: 100, originalAmount: null }
  const us = { ...stock }, tw = { ...stock, market: '台股', currency: 'TWD', stockCode: '2330' }
  const h = harness(t, { panelData: {
    basic: { snapshot: { usdExchangeRate: null } },
    deposits: { snapshot: { usdExchangeRate: null, deposits: [legacy] } },
    stocks: { snapshot: { usdExchangeRate: null, stocks: [us, tw] }, transactionRates: { '2026-09-01': 30 } },
    funds: { snapshot: { usdExchangeRate: null, funds: [{ fundCode: 'F1', units: 10, currentValue: 123, estimatedDividend: null }] },
      fundMasters: [{ fundCode: 'F1', twdPerUnit: 99, dividendPerUnit: 5 }] }
  } })
  await h.view.loadFormData()
  assert.equal(h.view.form.deposits[0].amount, 100)
  assert.equal(h.view.form.usdExchangeRate, 31.2)
  assert.equal(h.view.form.funds[0].currentValue, 123)
  assert.equal(h.view.form.funds[0].estimatedDividend, null)
  assert.equal(h.view.form.stocks[0].brokerRows[0].transactionExchangeRate, 30)
  assert.equal(h.view.stockCost(h.view.form.stocks[0]), 3000)
  assert.equal(h.view.form.stocks[1].brokerRows[0].transactionExchangeRate, null)
  await h.view.submit()
  const payload = h.calls.find(call => call.name === 'update').args[1]
  assert.equal(payload.usdExchangeRate, 31.2)
  assert.equal(payload.deposits[0].originalAmount, 100)
  assert.equal(payload.stocks[0].transactionExchangeRate, 30)
  assert.equal(payload.funds[0].currentValue, 123)
})

test('failed required panel blocks save; retry preserves successful row identity', async t => {
  const h = harness(t, { handlers: { stocksPanel: () => { throw Error('stocks unavailable') } },
    panelData: { deposits: { snapshot: { deposits: [{ id: 42, currency: 'TWD', amount: 25 }] } } } })
  await assert.rejects(h.view.loadFormData(), /必要區塊/)
  const row = h.view.form.deposits[0]
  await h.view.submit()
  assert.equal(h.calls.some(call => call.name === 'update'), false)
  assert.ok(h.messages.some(({ message }) => String(message).includes('完整重新載入')))
  delete h.handlers.stocksPanel
  await h.view.retryPanel('stocks')
  assert.equal(h.view.form.deposits[0], row)
  assert.equal(h.view.formBlocked.value, false)
  assert.deepEqual(h.calls.map(call => call.name), [...panels.map(panel => `${panel}Panel`), 'stocksPanel'])
})

test('incomplete loading, canonical lock, and route mismatch block writes with actionable messages', async t => {
  const pending = Object.fromEntries(panels.map(panel => [panel, deferred()]))
  const loading = harness(t, { handlers: Object.fromEntries(panels.map(panel => [`${panel}Panel`, () => pending[panel].promise])) })
  const load = loading.view.loadFormData()
  await flush()
  await loading.view.submit()
  assert.equal(loading.calls.some(call => call.name === 'update' || call.name === 'create'), false)
  assert.ok(loading.messages.some(({ message }) => String(message).includes('資料載入中')))
  panels.forEach(panel => pending[panel].resolve(envelope(panel)))
  await load

  const canonical = harness(t)
  await canonical.view.loadFormData()
  canonical.view.canonicalReloadRequired.value = true
  await canonical.view.submit()
  assert.equal(canonical.calls.some(call => call.name === 'update' || call.name === 'create'), false)
  assert.ok(canonical.messages.some(({ message }) => String(message).includes('尚未完整讀回')))

  const routeMismatch = harness(t)
  await routeMismatch.view.loadFormData()
  routeMismatch.view.loadedFormKey.value = 'other-snapshot'
  await routeMismatch.view.submit()
  assert.equal(routeMismatch.calls.some(call => call.name === 'update' || call.name === 'create'), false)
  assert.ok(routeMismatch.messages.some(({ message }) => String(message).includes('完整重新載入')))
})

test('ready edit form keeps the existing single PUT save path', async t => {
  const h = harness(t)
  await h.view.loadFormData()
  assert.equal(h.view.canSubmit.value, true)
  await h.view.submit()
  assert.equal(h.calls.filter(call => call.name === 'update').length, 1)
  assert.equal(h.calls.some(call => call.name === 'create'), false)
})

test('mixed version or effective FX never enables editing or submit', async t => {
  for (const change of [{ snapshotVersion: 'v2' }, { effectiveUsdExchangeRate: 33 }]) {
    const h = harness(t, { panelData: { funds: change } })
    await assert.rejects(h.view.loadFormData(), /版本不一致/)
    assert.equal(h.view.panelContext.value.mismatch, true)
    await h.view.submit()
    assert.equal(h.calls.length, 4)
  }
})

test('route changes and unmount fence late success, failure, finally and timers', async t => {
  const pending = []
  const h = harness(t, { handlers: Object.fromEntries(panels.map(panel => [`${panel}Panel`, id => {
    const d = deferred(); pending.push({ panel, id, ...d }); return d.promise
  }])) })
  const first = h.view.loadFormData()
  await flush()
  h.route.params.id = '8'
  await flush()
  pending.filter(p => p.id === '7').forEach((p, i) => i ? p.resolve(envelope(p.panel, p.id)) : p.reject(Error('old failure')))
  await first
  assert.equal(h.view.loading.value, true)
  assert.equal(h.view.loadedFormKey.value, null)
  assert.equal(h.timers.size, 0)
  pending.filter(p => p.id === '8').forEach(p => p.resolve(envelope(p.panel, p.id)))
  await flush()
  assert.equal(h.view.loadedFormKey.value, '8')
  assert.equal(h.view.loading.value, false)
  assert.equal(h.timers.size, 1)
  const last = h.view.loadFormData()
  await flush()
  h.close()
  pending.slice(-4).forEach(p => p.resolve(envelope(p.panel, p.id)))
  await last
  assert.equal(h.timers.size, 0)
})

test('date refresh starts despite pending polling and old results cannot overwrite the new date', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock }] } } } })
  await h.view.loadFormData()
  const oldPrice = deferred(), oldFx = deferred(), oldFunds = deferred()
  h.handlers.prices = date => date === '2026-09-23' ? oldPrice.promise : [{ market: '美股', stockCode: 'TEST', price: 70 }]
  const poll = h.view.loadAllPrices()
  await flush()
  h.handlers.exchangeRate = date => date === '2026-09-22' ? oldFx.promise : { midRate: 32 }
  h.handlers.getFunds = date => date === '2026-09-22' ? oldFunds.promise : []
  h.view.form.snapshotDate = '2026-09-22'
  await flush()
  h.view.form.snapshotDate = '2026-09-21'
  await flush()
  assert.equal(h.view.dateLoading.value, false)
  assert.equal(h.view.form.usdExchangeRate, 32)
  assert.equal(h.view.form.stocks[0].latestPrice, 70)
  oldPrice.resolve([{ market: '美股', stockCode: 'TEST', price: 999 }])
  oldFx.resolve({ midRate: 999 }); oldFunds.resolve([{ fundCode: 'OLD', twdPerUnit: 999 }])
  await poll; await flush()
  assert.equal(h.view.form.usdExchangeRate, 32)
  assert.equal(h.view.form.stocks[0].latestPrice, 70)
  assert.equal(h.view.fundMasterMap.value.OLD, undefined)
  assert.deepEqual(h.calls.filter(c => c.name === 'prices').map(c => c.args[0]), ['2026-09-23', '2026-09-22', '2026-09-21'])
})

test('date failure stays locked until successful retry; passive quotes do not dirty saved drafts', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock }] } } } })
  await h.view.loadFormData()
  h.handlers.prices = () => [{ market: '美股', stockCode: 'TEST', price: 70, dividendRate: 0.99 }]
  await h.view.loadAllPrices()
  assert.equal(h.view.userEdited.value, false)
  assert.equal(h.view.form.stocks[0].dividendRate, 0.02)
  h.handlers.exchangeRate = () => { throw Error('no FX') }
  h.view.form.snapshotDate = '2026-09-22'
  await flush()
  assert.equal(h.view.formBlocked.value, true)
  assert.match(h.view.dateError.value.message, /no FX/)
  await h.view.submit()
  assert.equal(h.calls.some(c => c.name === 'update'), false)
  assert.ok(h.messages.some(({ message }) => String(message).includes('資料尚未完整載入')))
  delete h.handlers.exchangeRate
  await h.view.reloadDateData()
  assert.equal(h.view.formBlocked.value, false)
})

test('date switch clears cancelled manual refresh state without allowing its late quote', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock }] } } } })
  await h.view.loadFormData()
  const old = deferred()
  h.handlers.prices = date => date === '2026-09-23' ? old.promise : [{ market: '美股', stockCode: 'TEST', price: 70 }]
  const manual = h.view.refreshAllPrices()
  await flush()
  assert.equal(h.view.refreshingAll.value, true)
  h.view.form.snapshotDate = '2026-09-22'
  await flush()
  assert.equal(h.view.refreshingAll.value, false)
  assert.equal(h.view.formBlocked.value, false)
  old.resolve([{ market: '美股', stockCode: 'TEST', price: 999 }])
  await manual
  assert.equal(h.view.form.stocks[0].latestPrice, 70)
})

test('new snapshot bootstrap remains usable and validation can POST once', async t => {
  const h = harness(t, { id: null })
  await h.view.loadFormData()
  assert.equal(h.view.loadedFormKey.value, 'new')
  assert.equal(h.view.formBlocked.value, false)
  await h.view.submit()
  assert.equal(h.calls.filter(c => c.name === 'create').length, 1)
  assert.equal(h.calls.some(c => c.name.endsWith('Panel')), false)
  assert.deepEqual(h.navigations, ['/snapshots/8/edit'])
})

test('canonical partial readback rejects second PUT and retry adopts fresh IDs despite list failure', async t => {
  let saved = false
  const h = harness(t, { handlers: {
    depositsPanel: id => envelope('deposits', id, { snapshot: { deposits: [{ id: saved ? 90 : 42, currency: 'TWD', amount: 25 }] } }),
    stocksPanel: id => { if (saved) throw Error('canonical stock read failed'); return envelope('stocks', id) },
    update: () => { saved = true }, fetchSnapshots: () => { throw Error('list unavailable') }
  } })
  await h.view.loadFormData()
  await h.view.submit()
  assert.equal(h.view.canonicalReloadRequired.value, true)
  assert.equal(h.view.form.deposits[0].id, 90)
  await h.view.submit()
  assert.equal(h.calls.filter(c => c.name === 'update').length, 1)
  delete h.handlers.stocksPanel
  await h.view.retryPanel('stocks')
  assert.equal(h.view.canonicalReloadRequired.value, false)
  await h.view.submit()
  assert.equal(h.calls.filter(c => c.name === 'update')[1].args[1].deposits[0].id, 90)
  assert.equal(h.view.formBlocked.value, false)
})

test('row/code/transaction removal fences manual quote and FX callbacks', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock }] } } } })
  await h.view.loadFormData()
  const pendingPrice = deferred(), pendingFx = deferred()
  h.handlers.prices = () => pendingPrice.promise
  h.handlers.exchangeRate = () => pendingFx.promise
  const row = h.view.form.stocks[0], br = row.brokerRows[0]
  const price = h.view.fetchPrice(row)
  const fx = h.view.onUsTransactionDateChange(br, br.transactionDate)
  await flush()
  row.stockCode = 'CHANGED'
  row.brokerRows = []
  pendingPrice.resolve([{ market: '美股', stockCode: 'TEST', price: 999 }])
  pendingFx.resolve({ midRate: 999 })
  await Promise.all([price, fx])
  assert.equal(row.latestPrice, null)
  assert.equal(br.transactionExchangeRate, null)
})

test('missing transaction-day FX clears the preceding date rate to allow snapshot fallback', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock, transactionExchangeRate: 30 }] } } } })
  await h.view.loadFormData()
  h.handlers.exchangeRate = () => ({}) // legacy endpoint maps an absent on-date lookup to an empty object
  const br = h.view.form.stocks[0].brokerRows[0]
  br.transactionDate = '2026-09-02'
  await h.view.onUsTransactionDateChange(br, br.transactionDate)
  assert.equal(br.transactionExchangeRate, null)
  assert.equal(h.view.effectiveRate(br), 31.2)
})

test('superseded row reads clear cancelled flags while old finally leaves the new request loading', async t => {
  const h = harness(t, { panelData: { stocks: { snapshot: { stocks: [{ ...stock }] } } } })
  await h.view.loadFormData()
  const first = deferred(), second = deferred()
  let count = 0
  h.handlers.prices = () => (++count === 1 ? first.promise : second.promise)
  const row = h.view.form.stocks[0]
  const price = h.view.fetchPrice(row)
  await flush()
  const dividend = h.view.fetchDividendRate(row)
  await flush()
  assert.equal(row._fetchingPrice, false)
  assert.equal(row._fetchingDividend, true)
  first.resolve([{ market: '美股', stockCode: 'TEST', price: 999 }])
  await price
  assert.equal(row._fetchingDividend, true)
  row.stockCode = ''
  second.resolve([{ market: '美股', stockCode: 'TEST', dividendRate: 0.9 }])
  await dividend
  assert.equal(row._fetchingDividend, false)
  assert.equal(row.latestPrice, null)
  assert.equal(row.dividendRate, 0.02)
})

test('old save failure after A to B to A cannot unlock the current save', async t => {
  const old = deferred(), current = deferred()
  let writes = 0
  const h = harness(t, { handlers: { update: () => (++writes === 1 ? old.promise : current.promise) } })
  await h.view.loadFormData()
  const first = h.view.submit()
  await flush()
  h.route.params.id = '8'; await flush()
  h.route.params.id = '7'; await flush()
  const second = h.view.submit()
  await flush()
  old.reject(Error('late old save'))
  await first
  assert.equal(h.view.saving.value, true)
  assert.equal(h.messages.some(m => String(m.message).includes('late old save')), false)
  current.resolve({}); await second
  assert.equal(h.view.saving.value, false)
})

const bond = { stockCode: '00001B', stockName: '測試債券 ETF', lentShares: 300,
  totalHeldShares: 570, estimatedValue: 12000, canCombine: true }
const equity = { stockCode: '9991', stockName: '測試股票', lentShares: 20,
  totalHeldShares: 20, estimatedValue: 800, canCombine: true }
const cashRows = [200, 70].map((shares, index) => ({
  market: '台股', stockCode: bond.stockCode, stockName: bond.stockName, brokerId: index + 1, shares,
  currentValue: shares * 40, investmentCost: shares * 30, dividendRate: 0.01
}))
const stocksData = (lentPositions, stocks = cashRows) => ({ snapshot: { stocks }, lentPositions })

// 以固定回應驗證畫面採用 BFF 結果，測試端不重做核對或估值。
const preview = {
  positions: [{ ...bond, heldValue: 22800 }], standalone: [{ ...equity, heldValue: 800 }],
  stockCount: 2, totalValue: 12800, twValue: 23600, warnings: []
}
const previewCalls = h => h.calls.filter(c => c.name === 'lentPreview')
function previewHarness(t, options = {}) {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: Date.now() })
  const h = harness(t, { panelData: { stocks: stocksData([bond, equity]) }, ...options,
    handlers: { lentPreview: () => preview, ...options.handlers } })
  h.tick = async () => { await flush(); t.mock.timers.tick(600); await flush() }
  return h
}

test('只送出借標的現股草稿，顯示 BFF 台股小計、全出借及持有，損益與 PUT 只含現股', async t => {
  const h = previewHarness(t, { panelData: { stocks: stocksData([bond, equity]),
    deposits: { snapshot: { deposits: [{ currency: 'TWD', amount: 500 }] } } } })
  const v = h.view
  await v.loadFormData()
  assert.equal(h.calls.length, 4)
  assert.equal(v.lendingPending.value, true)
  await h.tick()
  const [id, draft] = previewCalls(h)[0].args
  assert.equal(id, 7)
  assert.deepEqual(draft, { snapshotVersion: 'v1', snapshotDate: '2026-09-23', twCashValue: 10800, twStockCount: 1,
    groups: [{ stockCode: bond.stockCode, cashValue: 10800, brokerRows: [{ brokerId: 1, shares: 200 }, { brokerId: 2, shares: 70 }] }] })
  const [row] = v.twStocks.value
  assert.equal(v.stockShares(row), 270)
  assert.equal(v.lendingFor(row).totalHeldShares, 570)
  assert.equal(v.lendingFor(row).heldValue, 22800)
  assert.equal(v.twStockCount.value, 2)
  assert.deepEqual(v.twLending.value.standalone, preview.standalone)
  assert.deepEqual(v.twSummary.value, { value: 23600, cost: 8100, profit: 2700, profitRate: 1 / 3, dividend: 108 })
  assert.equal(v.summaryTotalAssets.value, 24100)
  assert.doesNotThrow(() => h.render())
  await v.submit()
  const payload = h.calls.find(c => c.name === 'update').args[1]
  assert.deepEqual(payload.stocks.map(r => [r.brokerId, r.shares, r.currentValue, r.estimatedDividend]),
    [[1, 200, 8000, 80], [2, 70, 2800, 28]])
  assert.doesNotMatch(JSON.stringify(payload), /lent|totalHeldShares|heldValue|estimatedValue|9991/)
  assert.equal(v.hasLending.value, false)
  await h.tick()
  assert.equal(v.summaryTotalAssets.value, 24100)
})

test('全出借且無現股列送空群組，缺價只顯示已確認股數及提示', async t => {
  const missing = { ...equity, estimatedValue: null, heldValue: 0 }
  const h = previewHarness(t, { panelData: { stocks: stocksData([missing], []) }, handlers: {
    lentPreview: () => ({ positions: [], standalone: [missing], stockCount: 1, twValue: 0, totalValue: 0, warnings: ['出借市值待確認'] })
  } })
  const v = h.view
  await v.loadFormData()
  await h.tick()
  assert.deepEqual(previewCalls(h)[0].args[1].groups, [])
  assert.equal(v.panelStates.stocks.empty, false)
  assert.equal(v.twStockCount.value, 1)
  assert.equal(v.twLending.value.standalone[0].totalHeldShares, 20)
  assert.equal(v.summaryTotalAssets.value, 0)
  assert.deepEqual(v.flattenStocks(), [])
  assert.match(v.twLending.value.warnings[0], /待確認/)
})

test('券商或股數變更立即撤下舊預覽，未完成的股數傳 null，重複群組交由 BFF 核對', async t => {
  const h = previewHarness(t)
  const v = h.view
  await v.loadFormData()
  await h.tick()
  const [row] = v.twStocks.value
  const [a] = row.brokerRows
  v.form.notes = '測試'
  a.investmentCost += 1
  await h.tick()
  assert.equal(previewCalls(h).length, 1)
  assert.equal(v.twLending.value.totalValue, 12800)
  h.handlers.lentPreview = () => ({ ...preview, positions: [], twValue: 11600, totalValue: 800, warnings: ['現股明細已變更'] })
  a.sharesStr = ''
  assert.equal(v.hasLending.value, false)
  await h.tick()
  assert.equal(previewCalls(h).at(-1).args[1].groups[0].brokerRows[0].shares, null)
  assert.equal(v.summaryTotalAssets.value, 11600)
  a.brokerId = null
  assert.equal(v.hasLending.value, false)
  v.addStock('台股')
  v.twStocks.value[1].stockCode = bond.stockCode
  v.addStock('台股')
  v.twStocks.value[2].stockCode = '9992'
  await h.tick()
  const { groups, twStockCount } = previewCalls(h).at(-1).args[1]
  assert.equal(twStockCount, 3)
  assert.deepEqual(groups.map(g => g.stockCode), [bond.stockCode, bond.stockCode])
  assert.equal(groups[0].brokerRows[0].brokerId, null)
  assert.equal(v.lendingFor(row), undefined)
  assert.match(v.twLending.value.warnings[0], /明細已變更/)
})

test('四區塊完成前與無出借紀錄時不預覽，失敗時不帶入舊值', async t => {
  const pending = deferred()
  const h = previewHarness(t, { handlers: { fundsPanel: () => pending.promise } })
  const load = h.view.loadFormData()
  await h.tick()
  assert.equal(previewCalls(h).length, 0)
  pending.resolve(envelope('funds'))
  await load
  await h.tick()
  assert.equal(h.view.summaryTotalAssets.value, 23600)
  h.handlers.lentPreview = () => { throw Error('timeout') }
  h.view.twStocks.value[0].latestPrice = 41
  await h.tick()
  assert.equal(h.view.summaryTotalAssets.value, 11070)
  assert.match(h.view.twLending.value.warnings[0], /未計入出借/)
  assert.equal(h.view.canSubmit.value, true)
  h.handlers.stocksPanel = id => envelope('stocks', id, stocksData([]))
  await h.view.loadFormData()
  await h.tick()
  assert.equal(previewCalls(h).length, 2)
  assert.deepEqual(h.view.twLending.value.warnings, [])
})

test('SSE 合併價格更新，在途只留最新一筆待送，持續更新仍會顯示已完成的預覽', async t => {
  const snapshotDate = quotes.marketToday('台股')
  const panelData = Object.fromEntries(panels.map(panel => [panel, { snapshot: { snapshotDate } }]))
  panelData.stocks.snapshot.stocks = cashRows
  panelData.stocks.lentPositions = [bond, equity]
  const h = previewHarness(t, { panelData })
  const v = h.view
  await v.loadFormData()
  await h.tick()
  const next = deferred()
  h.handlers.lentPreview = () => next.promise
  const quote = price => v.applyLivePrice({ market: '台股', stockCode: bond.stockCode, price, quoteStatus: 'LIVE',
    tradingDate: snapshotDate, updatedAt: `${snapshotDate}T10:00:${price}+08:00`, priceChange: 1, changePercent: 1 })
  quote(41)
  quote(42)
  await h.tick()
  assert.equal(previewCalls(h).length, 2)
  assert.equal(previewCalls(h)[1].args[1].twCashValue, 11340)
  assert.equal(v.summaryTotalAssets.value, 23600)
  assert.equal(v.lendingPending.value, true)
  quote(43)
  await h.tick()
  assert.equal(previewCalls(h).length, 2)
  h.handlers.lentPreview = () => ({ ...preview, twValue: 24410 })
  next.resolve({ ...preview, twValue: 24140 })
  await flush()
  assert.equal(v.summaryTotalAssets.value, 24140)
  assert.equal(v.lendingPending.value, true)
  await h.tick()
  assert.equal(previewCalls(h)[2].args[1].groups[0].cashValue, 11610)
  assert.equal(v.summaryTotalAssets.value, 24410)
  assert.equal(v.lendingPending.value, false)
  assert.equal(v.userEdited.value, false)
})

test('日期、複製、重載和切頁取消在途預覽，忽略晚到回應，不傳舊版出借或污染新增頁', async t => {
  const h = previewHarness(t, { handlers: {
    listSnapshots: () => [{ id: 6, snapshotDate: '2000-01-01' }],
    get: () => ({ stocks: [cashRows[0]], lentPositions: [equity] })
  } })
  const v = h.view
  await v.loadFormData()
  const old = []
  h.handlers.lentPreview = () => { const pending = deferred(); old.push(pending); return pending.promise }
  await h.tick()
  for (const change of [() => { v.form.snapshotDate = '2026-09-01' }, () => v.copyPrevStocks(), () => v.loadFormData(),
    () => { h.route.params.id = '8' }, () => { h.route.params.id = 'new' }]) {
    const call = previewCalls(h).at(-1)
    await change()
    assert.equal(call.args[2].signal.aborted, true)
    await h.tick()
  }
  assert.equal(previewCalls(h)[1].args[1].snapshotDate, '2026-09-01')
  assert.deepEqual(previewCalls(h)[2].args[1].groups[0].brokerRows, [{ brokerId: 1, shares: 200 }])
  assert.equal(previewCalls(h).length, 5)
  old.forEach(d => d.resolve(preview))
  await flush()
  assert.equal(v.loadedFormKey.value, 'new')
  assert.equal(v.twStocks.value.length, 0)
  assert.equal(v.summaryTotalAssets.value, 0)
  assert.equal(v.hasLending.value, false)
})
