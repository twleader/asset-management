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
  const hooks = [], mountHooks = [], timers = new Map(), calls = [], messages = [], navigations = []
  const stream = { quotes: () => [], visible: () => false, overlay: quote => quote,
    subscribe(listener) { this.listener = listener; return () => listener.onPause() } }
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
    livePriceStream: stream,
    ElMessage: Object.fromEntries(['error', 'warning', 'success'].map(kind => [kind, message => messages.push({ kind, message })])),
    ElMessageBox: { confirm: async () => {} }, Sortable: { create: () => ({ destroy() {}, option() {} }) },
    ArrowLeft: {}, Plus: {}, Delete: {}, Operation: {}, InfoFilled: {}, TaiwanMap: {}, UsFlag: {}, StockAnalysisDialog: {},
    SnapshotFormPanelState: {}, onMounted: hook => mountHooks.push(hook), onUnmounted: hook => hooks.push(hook),
    setInterval: callback => { timers.set(++timerSeq, callback); return timerSeq }, clearInterval: key => timers.delete(key) }
  const component = new Function(...Object.keys(deps), compiled + '\nreturn component')(...Object.values(deps))
  const scope = vue.effectScope()
  let view
  scope.run(() => { view = component.setup({}, { expose() {} }) })
  view.formRef.value = { validate: async () => true }
  let closed = false
  const close = () => { if (closed) return; closed = true; hooks.forEach(hook => hook()); scope.stop() }
  t.after(close)
  return { view, route, api, handlers, calls, messages, timers, store, navigations, close, stream,
    async mount() { mountHooks.forEach(hook => hook()); await flush() },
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
  positions: [{ ...bond, heldValue: 22800, heldShares: 570, heldCost: 17100, heldAvgCost: 30, heldProfit: 5700,
    heldProfitRate: 0.333333, heldDividend: 228 }], standalone: [{ ...equity, heldValue: 800 }],
  stockCount: 2, totalValue: 12800, twValue: 23600, twCost: 17100, twProfit: 5700, twProfitRate: 0.333333, twDividend: 228,
  warnings: []
}
const previewCalls = h => h.calls.filter(c => c.name === 'lentPreview')
function previewHarness(t, options = {}) {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: Date.now() })
  const h = harness(t, { panelData: { stocks: stocksData([bond, equity]) }, ...options,
    handlers: { lentPreview: () => preview, ...options.handlers } })
  h.tick = async () => { await flush(); t.mock.timers.tick(600); await flush() }
  return h
}

test('只送出借標的現股草稿，顯示 BFF 台股小計、全出借及持有，損益含出借而 PUT 只含現股', async t => {
  const h = previewHarness(t, { panelData: { stocks: stocksData([bond, equity]),
    deposits: { snapshot: { deposits: [{ currency: 'TWD', amount: 500 }] } } } })
  const v = h.view
  await v.loadFormData()
  assert.equal(h.calls.length, 4)
  assert.equal(v.lendingPending.value, true)
  await h.tick()
  const [id, draft] = previewCalls(h)[0].args
  assert.equal(id, 7)
  assert.deepEqual(draft, { snapshotVersion: 'v1', snapshotDate: '2026-09-23', twCashValue: 10800, twCashCost: 8100, twCashDividend: 108,
    twStockCount: 1, groups: [{ stockCode: bond.stockCode, cashValue: 10800, dividend: 108,
      brokerRows: [{ brokerId: 1, shares: 200, cost: 6000 }, { brokerId: 2, shares: 70, cost: 2100 }] }] })
  const [row] = v.twStocks.value
  assert.equal(v.stockShares(row), 270)
  assert.equal(v.lendingFor(row).totalHeldShares, 570)
  assert.equal(v.lendingFor(row).heldValue, 22800)
  assert.equal(v.twStockCount.value, 2)
  assert.deepEqual(v.twLending.value.standalone, preview.standalone)
  assert.deepEqual(v.twSummary.value, { value: 23600, cost: 17100, profit: 5700, profitRate: 0.333333, dividend: 228 })
  assert.deepEqual([v.heldCost(row), v.heldProfit(row), v.heldAvgCost(row), v.heldDividend(row)], [17100, 5700, 30, 228])
  assert.equal(v.summaryTotalAssets.value, 24100)
  assert.doesNotThrow(() => h.render())
  await v.submit()
  const payload = h.calls.find(c => c.name === 'update').args[1]
  assert.deepEqual(payload.stocks.map(r => [r.brokerId, r.shares, r.currentValue, r.estimatedDividend]),
    [[1, 200, 8000, 80], [2, 70, 2800, 28]])
  assert.doesNotMatch(JSON.stringify(payload), /lent|[hH]eld|estimatedValue|twCost|twCash|9991/)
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
  await h.tick()
  assert.equal(previewCalls(h).length, 1)
  const slow = deferred()
  h.handlers.lentPreview = () => slow.promise
  a.investmentCost += 200
  assert.equal(v.hasLending.value, false)
  assert.equal(v.lendingPending.value, true)
  assert.equal(v.twSummary.value.cost, 8300) // 預覽完成前只含現股
  await h.tick()
  const costDraft = previewCalls(h)[1].args[1]
  assert.deepEqual([costDraft.twCashCost, costDraft.groups[0].brokerRows[0].cost], [8300, 6200])
  h.handlers.lentPreview = () => ({ ...preview, twCost: 18000 })
  a.investmentCost += 100
  assert.equal(previewCalls(h)[1].args[2].signal.aborted, true)
  slow.resolve({ ...preview, twCost: 17600 })
  await h.tick()
  assert.equal(v.twSummary.value.cost, 18000, '舊成本的回應不得蓋過新草稿')
  row.storedEstimatedDividend = 500
  assert.equal(v.lendingPending.value, true)
  await h.tick()
  assert.deepEqual([previewCalls(h).at(-1).args[1].twCashDividend, previewCalls(h).at(-1).args[1].groups[0].dividend], [500, 500])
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

test('非出借標的的成本變更也立即作廢預覽並送出新合計', async t => {
  const other = { ...cashRows[0], stockCode: '9992', stockName: '其他持股', shares: 10, investmentCost: 300, currentValue: 400 }
  const h = previewHarness(t, { panelData: { stocks: stocksData([bond, equity], [...cashRows, other]) } })
  const v = h.view
  await v.loadFormData()
  await h.tick()
  assert.equal(v.hasLending.value, true)
  v.twStocks.value.find(row => row.stockCode === '9992').brokerRows[0].investmentCost = 350
  assert.equal(v.hasLending.value, false)
  assert.equal(v.lendingPending.value, true)
  assert.equal(previewCalls(h)[0].args[2].signal.aborted, true)
  await h.tick()
  assert.deepEqual(previewCalls(h).map(call => call.args[1].twCashCost), [8400, 8450])
  assert.deepEqual(previewCalls(h)[1].args[1].groups.map(group => group.stockCode), [bond.stockCode])
})

test('成本或市值未知時該列維持現股數字並提示，小計採 BFF 結果', async t => {
  const unknown = Object.fromEntries(['heldShares', 'heldCost', 'heldAvgCost', 'heldProfit', 'heldProfitRate', 'heldDividend']
    .map(key => [key, null]))
  const h = previewHarness(t, { handlers: { lentPreview: () => ({ ...preview, positions: [{ ...preview.positions[0], ...unknown }],
    twCost: 8100, twProfit: 2700, twProfitRate: 0.333333, twDividend: 108 }) } })
  const v = h.view
  await v.loadFormData()
  await h.tick()
  const [row] = v.twStocks.value
  assert.ok(v.lendingFor(row))
  assert.equal(v.heldFor(row), null)
  assert.deepEqual([v.heldCost(row), v.heldProfit(row), v.heldAvgCost(row), v.heldDividend(row)], [8100, 2700, 30, 108])
  assert.deepEqual(v.twSummary.value, { value: 23600, cost: 8100, profit: 2700, profitRate: 0.333333, dividend: 108 })
  assert.doesNotThrow(() => h.render())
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
  const shown = v.twLending.value
  quote(41)
  quote(42)
  await flush()
  assert.equal(v.twLending.value, shown, '股價變動保留上次完整預覽')
  assert.equal(previewCalls(h)[0].args[2].signal.aborted, false)
  await h.tick()
  assert.equal(v.twLending.value, shown)
  assert.deepEqual([previewCalls(h)[1].args[1].twCashCost, previewCalls(h)[1].args[1].twCashDividend], [8100, 113.4])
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
  assert.deepEqual(previewCalls(h)[2].args[1].groups[0].brokerRows, [{ brokerId: 1, shares: 200, cost: 6000 }])
  assert.equal(previewCalls(h).length, 5)
  old.forEach(d => d.resolve(preview))
  await flush()
  assert.equal(v.loadedFormKey.value, 'new')
  assert.equal(v.twStocks.value.length, 0)
  assert.equal(v.summaryTotalAssets.value, 0)
  assert.equal(v.hasLending.value, false)
})

// t666。台股兩券商現股 10 股，出借 4 股。美英股同代號，表單報價刻意與儀表板不同。
const loan = { ...bond, lentShares: 4, totalHeldShares: 14, estimatedValue: 400 }
const saved = {
  basis: 'LENT_CLOSE', totalAssets: 4200, totalDeposit: 200, totalFundValue: 300,
  twStockValue: 1400, usStockValue: 2000, ukStockValue: 300,
  cashValues: { '台股_00001B': 1000, '美股_TEST': 2000, '英股_TEST': 300 },
  lending: { positions: [{ ...loan, heldValue: 1400, heldShares: 14, heldCost: 1120, heldAvgCost: 80, heldProfit: 280,
    heldProfitRate: 0.25, heldDividend: 14 }], standalone: [], stockCount: 1, totalValue: 400, twValue: 1400,
  twCost: 1120, twProfit: 280, twProfitRate: 0.25, twDividend: 14, warnings: [] }
}
const live = {
  ...saved, basis: 'LIVE', totalAssets: 3850.25, twStockValue: 1050,
  cashValues: { ...saved.cashValues, '台股_00001B': 1050 },
  lending: { positions: [], standalone: [], stockCount: 1, totalValue: 0, twValue: 1050, warnings: [] }
}
function savedPanels(snapshotDate = '2026-09-23') {
  const tw = [6, 4].map((shares, i) => ({ ...cashRows[i], shares, investmentCost: shares * 80, currentValue: shares * 100 }))
  return {
    basic: { snapshot: { snapshotDate, totalAssets: 3800 } },
    deposits: { snapshot: { snapshotDate, deposits: [{ currency: 'TWD', amount: 200 }] } },
    funds: { snapshot: { snapshotDate, funds: [{ currentValue: 300, investmentAmount: 240 }] } },
    stocks: { snapshot: { snapshotDate, stocks: [...tw, { ...stock, currentValue: 2000 }, { ...stock, market: '英股', currentValue: 300 }] },
      mergedStocks: [{ market: '台股', stockCode: loan.stockCode, stockPrice: 101 }], lentPositions: [loan], assetSummary: saved }
  }
}
const stockCalls = h => h.calls.filter(c => c.name === 'stocksPanel')

test('四區塊一致的首次畫面即含出借及各市場現值，已存狀態不另送預覽且存檔只送券商現股', async t => {
  const pending = deferred()
  const panelData = savedPanels()
  const h = previewHarness(t, { panelData, handlers: { fundsPanel: () => pending.promise } })
  const v = h.view
  const first = []
  const stop = vue.watch(v.panelsReady, ready => {
    if (ready) first.push([v.summaryTotalAssets.value, v.twSummary.value.value, v.twLending.value.totalValue])
  }, { flush: 'sync' })
  const load = v.loadFormData()
  await h.tick()
  assert.equal(v.panelsReady.value, false)
  assert.equal(v.twSummary.value.value, 1400)
  assert.deepEqual(first, [])
  pending.resolve(envelope('funds', '7', panelData.funds))
  await load
  stop()
  assert.deepEqual(first, [[4200, 1400, 400]])
  assert.deepEqual([v.summaryDeposit.value, v.summaryFundValue.value, v.usSummary.value.value, v.ukSummary.value.value],
    [200, 300, 2000, 300])
  assert.deepEqual(v.form.stocks.map(v.stockValue), [1000, 2000, 300])
  const [row] = v.twStocks.value
  assert.equal(row.latestPrice, 101)
  assert.equal(v.stockShares(row), 10)
  assert.equal(v.lendingFor(row).totalHeldShares, 14)
  assert.equal(v.lendingFor(row).heldValue, 1400)
  assert.equal(v.twSummary.value.profit, 280)
  assert.equal(v.twSummary.value.cost, 1120)
  assert.equal(v.stockProfit(row), 200)
  assert.equal(v.heldProfit(row), 280)
  assert.equal(v.lendingPending.value, false)
  assert.equal(v.valuationLabel.value, '快照估值')
  assert.doesNotThrow(() => h.render())
  v.form.notes = '備註'
  v.form.deposits[0].notes = '存款備註'
  await h.tick()
  assert.equal(v.userEdited.value, false)
  assert.equal(h.calls.length, 4)
  await v.submit()
  const payload = h.calls.find(c => c.name === 'update').args[1]
  assert.deepEqual(payload.stocks.slice(0, 2).map(r => [r.shares, r.currentValue]), [[6, 606], [4, 404]])
  assert.doesNotMatch(JSON.stringify(payload), /assetSummary|cashValues|lent|heldValue|totalHeld|totalAssets/)
  assert.equal(v.summaryTotalAssets.value, 4200)
  assert.equal(previewCalls(h).length, 0)
})

test('首輪連線、SSE 與報價更新不改為草稿，僅在定時、恢復可見與主動更新時讀取同頁估值', async t => {
  const snapshotDate = quotes.marketToday('台股')
  const panelData = savedPanels(snapshotDate)
  const h = previewHarness(t, { panelData })
  h.stream.visible = () => true
  await h.mount()
  const v = h.view
  const { onQuote, onCatchup, onPause } = h.stream.listener
  onCatchup()
  const [row] = v.twStocks.value
  for (const price of [111, 112]) {
    onQuote({ market: '台股', stockCode: loan.stockCode, price, quoteStatus: 'LIVE', tradingDate: snapshotDate,
      updatedAt: `${snapshotDate}T10:00:${price - 100}+08:00`, priceChange: 1, changePercent: 1 })
  }
  await h.tick()
  assert.equal(row.latestPrice, 112)
  assert.equal(v.stockValue(row), 1000)
  assert.equal(v.summaryTotalAssets.value, 4200)
  assert.equal(stockCalls(h).length, 1)
  assert.equal(h.timers.size, 1)
  v.form.notes = '保留備註'
  h.handlers.stocksPanel = id => envelope('stocks', id, { ...panelData.stocks, assetSummary: live, lentPositions: [] })
  h.timers.values().next().value()
  await h.tick()
  assert.equal(stockCalls(h).length, 2)
  assert.equal(v.twStocks.value[0], row)
  assert.equal(row.latestPrice, 112)
  assert.equal(v.form.notes, '保留備註')
  assert.equal(v.hasLending.value, false)
  assert.equal(v.stockValue(row), 1050)
  assert.equal(v.twSummary.value.value, 1050)
  assert.equal(v.summaryTotalAssets.value, 3850.25)
  assert.equal(v.valuationLabel.value, '即時估值')
  onPause()
  assert.equal(h.timers.size, 0)
  delete h.handlers.stocksPanel
  onCatchup()
  onCatchup()
  await h.tick()
  assert.equal(stockCalls(h).length, 3)
  assert.equal(v.summaryTotalAssets.value, 4200)
  assert.equal(v.twLending.value.totalValue, 400)
  h.handlers.prices = () => [{ market: '台股', stockCode: loan.stockCode, dividendRate: 0.05, price: 120,
    tradingDate: snapshotDate, quoteStatus: 'LIVE', updatedAt: `${snapshotDate}T10:00:30+08:00`, priceChange: 1, changePercent: 1 }]
  await v.fetchPriceForRow(row)
  await v.refreshAllPrices()
  await h.tick()
  assert.equal(stockCalls(h).length, 4)
  assert.equal(row.latestPrice, 120)
  assert.equal(v.userEdited.value, false)
  assert.equal(v.summaryTotalAssets.value, 4200)
  assert.equal(previewCalls(h).length, 0)
})

test('重讀失敗、選錯快照、版本或日期不符及估值缺漏時保留上次完整結果，成功後解除提示', async t => {
  const panelData = savedPanels()
  const h = previewHarness(t, { panelData })
  await h.view.loadFormData()
  h.stream.visible = () => true
  const v = h.view
  const next = { ...panelData.stocks, assetSummary: live, lentPositions: [] }
  for (const bad of [
    () => { throw Error('timeout') },
    () => envelope('stocks', '8', next),
    () => envelope('stocks', '7', { ...next, snapshotVersion: 'v2' }),
    () => envelope('stocks', '7', { ...next, snapshot: { ...next.snapshot, snapshotDate: '2026-09-24' } }),
    () => envelope('stocks', '7', { ...next, assetSummary: { ...live, cashValues: {} } }),
    () => ({ ...envelope('stocks', '7', next), warnings: ['LENT_HOLDINGS_UNAVAILABLE'] }),
    () => ({ ...envelope('stocks', '7', next), warnings: ['LIVE_ASSETS_UNAVAILABLE'] })
  ]) {
    h.handlers.stocksPanel = bad
    await v.refreshAssetSummary()
    assert.equal(v.valuationStale.value, true)
    assert.deepEqual(v.savedSummary.value, saved)
    assert.equal(v.formBlocked.value, false)
  }
  const unresolved = { ...live, basis: 'MIXED', lending: { ...live.lending, warnings: ['出借需核對'] } }
  h.handlers.stocksPanel = () => envelope('stocks', '7', { ...next, assetSummary: unresolved, lentPositions: [loan] })
  await v.refreshAssetSummary()
  assert.equal(v.valuationStale.value, false)
  assert.equal(v.valuationLabel.value, '分市場估值')
  assert.deepEqual(v.twLending.value.warnings, ['出借需核對'])
  assert.equal(v.hasLending.value, false)
  assert.equal(previewCalls(h).length, 0)
})

test('資產輸入才啟動出借試算，背景回應不蓋草稿，成功存檔後重新採用已存摘要', async t => {
  const panelData = savedPanels()
  const h = previewHarness(t, { panelData, handlers: {
    lentPreview: () => ({ ...saved.lending, twValue: 1410, positions: [{ ...loan, heldValue: 1410 }] })
  } })
  const v = h.view
  await v.loadFormData()
  h.stream.visible = () => true
  const pending = deferred()
  h.handlers.stocksPanel = () => pending.promise
  const refresh = v.refreshAssetSummary()
  v.form.deposits[0].amount = 201
  assert.equal(v.valuationLabel.value, '未儲存試算')
  assert.equal(v.lendingPending.value, true)
  assert.equal(v.hasLending.value, false)
  await h.tick()
  pending.resolve(envelope('stocks', '7', { ...panelData.stocks, assetSummary: live, lentPositions: [] }))
  await refresh
  assert.equal(v.savedSummary.value, null)
  assert.equal(v.form.deposits[0].amount, 201)
  assert.equal(v.stockValue(v.twStocks.value[0]), 1010)
  assert.equal(previewCalls(h).length, 1)
  assert.equal(previewCalls(h)[0].args[1].twCashValue, 1010)
  assert.equal(v.summaryTotalAssets.value, 4211)
  v.twStocks.value[0].brokerRows[0].sharesStr = '8'
  assert.equal(v.hasLending.value, false)
  h.handlers.lentPreview = () => ({ ...live.lending, twValue: 1010, warnings: ['現股明細已變更'] })
  await h.tick()
  assert.deepEqual(v.twLending.value.warnings, ['現股明細已變更'])
  assert.equal(v.summaryTotalAssets.value, 3811)
  await v.refreshAssetSummary()
  assert.equal(stockCalls(h).length, 2)
  h.handlers.stocksPanel = id => envelope('stocks', id, { ...panelData.stocks, assetSummary: { ...saved, totalDeposit: 201, totalAssets: 4201 } })
  await v.submit()
  await h.tick()
  assert.equal(v.userEdited.value, false)
  assert.equal(v.summaryTotalAssets.value, 4201)
  assert.equal(v.twLending.value.totalValue, 400)
  assert.equal(previewCalls(h).length, 2)
})

test('日期變更或複製後不沿用儀表板摘要，切換路由與新增頁隔離晚到估值', async t => {
  const panelData = savedPanels()
  const h = previewHarness(t, { panelData, handlers: {
    listSnapshots: () => [{ id: 6, snapshotDate: '2000-01-01' }],
    get: () => ({ stocks: [stock], assetSummary: live }),
    lentPreview: () => ({ ...live.lending, twValue: 0, warnings: ['快照版本或日期已變更'] })
  } })
  const v = h.view
  await v.loadFormData()
  v.form.snapshotDate = '2026-09-01'
  await h.tick()
  assert.equal(v.savedSummary.value, null)
  assert.equal(previewCalls(h)[0].args[1].snapshotDate, '2026-09-01')
  assert.deepEqual(v.twLending.value.warnings, ['快照版本或日期已變更'])
  await v.loadFormData()
  await v.copyPrevStocks()
  await h.tick()
  assert.equal(v.savedSummary.value, null)
  assert.deepEqual(previewCalls(h)[1].args[1].groups, [])
  await v.loadFormData()
  h.stream.visible = () => true
  const old = deferred()
  h.handlers.stocksPanel = id => id === '7' ? old.promise
    : envelope('stocks', id, { ...panelData.stocks, assetSummary: { ...live, basis: 'CLOSE' }, lentPositions: [] })
  const read = v.refreshAssetSummary()
  await flush()
  const signal = stockCalls(h).at(-1).args[1].signal
  h.route.params.id = '8'
  await h.tick()
  assert.equal(signal.aborted, true)
  old.resolve(envelope('stocks', '7', panelData.stocks))
  await read
  assert.equal(v.valuationLabel.value, '收盤估值')
  assert.equal(v.summaryTotalAssets.value, 3850.25)
  assert.equal(v.hasLending.value, false)
  h.route.params.id = 'new'
  await h.tick()
  assert.equal(v.savedSummary.value, null)
  assert.equal(v.summaryTotalAssets.value, 0)
  assert.equal(v.valuationLabel.value, '未儲存試算')
})
