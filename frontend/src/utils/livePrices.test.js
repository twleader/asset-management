import { heldLiveValue } from './lentHoldings.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import { parse, compileScript, compileTemplate } from 'vue/compiler-sfc'
import { computed, reactive, ref, watch, effectScope } from 'vue'
import { useLentSharesPreview } from './lentSharesPreview.js'
import { createLivePriceStream, createTrailingRefresh, mergeLiveQuote, patchLiveRow } from './livePrices.js'
import { createDashboardPanelLoader } from './dashboardPanelLoader.js'
import { marketToday, applyEnrichedQuote, isClosePending } from './displayQuote.js'
import { normalizeIntradaySession } from './intradaySession.js'
import { dashboardLiveIdentityMatches, isDashboardLivePriceEligible, isDashboardSnapshotRollover } from './dashboardLivePriceEligibility.js'

const today = marketToday('台股')
const yesterday = new Date(Date.parse(`${today}T00:00:00Z`) - 86400000).toISOString().slice(0, 10)
const quote = (overrides = {}) => ({ market: '台股', stockCode: '2330', tradingDate: today,
  quoteStatus: 'LIVE', price: 110, priceChange: 10, changePercent: 10,
  updatedAt: `${today}T10:00:02`, source: 'FUBON', ...overrides })
const older = () => quote({ price: 100, updatedAt: `${today}T10:00:01` })
const flush = async () => { for (let i = 0; i < 12; i++) await Promise.resolve() }
function deferred() { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b }); return { promise, resolve, reject } }
class Timers {
  time = 0; id = 0; tasks = new Map()
  visible = true
  add(fn, delay, interval = null) { const id = ++this.id; this.tasks.set(id, { fn, at: this.time + delay, interval }); return id }
  intervalCount() { return [...this.tasks.values()].filter(task => task.interval != null).length }
  options = { now: () => this.time, setTimer: (fn, delay) => this.add(fn, delay), clearTimer: id => this.tasks.delete(id), setInterval: (fn, delay) => this.add(fn, delay, delay), clearInterval: id => this.tasks.delete(id) }
  async tick(ms) {
    const target = this.time + ms
    for (;;) {
      const next = [...this.tasks].filter(([, task]) => task.at <= target).sort((a, b) => a[1].at - b[1].at)[0]
      if (!next) break
      this.time = next[1].at
      if (next[1].interval == null) this.tasks.delete(next[0]); else next[1].at += next[1].interval
      next[1].fn(); await flush()
    }
    this.time = target; await flush()
  }
}
function fixture({ todayForMarket, clock = new Timers(), maxQuotes = 3 } = {}) {
  const sources = [], events = new Set()
  const document = { hidden: false, addEventListener: (_, fn) => events.add(fn), removeEventListener: (_, fn) => events.delete(fn) }
  const stream = createLivePriceStream({ document, maxQuotes, setTimer: clock.options.setTimer, clearTimer: clock.options.clearTimer,
    ...(todayForMarket ? { marketToday: todayForMarket } : {}), connect() {
    const handlers = {}
    const source = { readyState: 0, closeCount: 0, addEventListener: (name, cb) => { handlers[name] = cb }, close() { this.closeCount++; this.readyState = 2 }, open() { this.readyState = 1; this.onopen?.() }, emit(value) { handlers['price-update']({ data: JSON.stringify(value) }) }, fail() { this.readyState = 2; this.onerror?.() } }
    sources.push(source); return source
  } })
  return { stream, sources, events, clock, hide(hidden) { document.hidden = hidden; for (const fn of events) fn() } }
}

// Parse the real SFC script and execute its actual declarations, rather than a copied handler.
function page(file, names, globals = {}, extra = '') {
  const { descriptor } = parse(readFileSync(new URL(file, import.meta.url), 'utf8'))
  const source = descriptor.scriptSetup.content
  const ast = compileScript(descriptor, { id: 'live-price-fixture' }).scriptSetupAst
  const snippets = ast.filter(node => (node.type === 'FunctionDeclaration' && names.includes(node.id.name))
    || (node.type === 'VariableDeclaration' && node.declarations.some(d => names.includes(d.id.name)))).map(node => source.slice(node.start, node.end))
  assert.equal(snippets.length, names.length, `all real declarations found: ${file}`)
  const context = vm.createContext({ console, AbortController, patchLiveRow, mergeLiveQuote, marketToday, isClosePending,
    applyEnrichedQuote, normalizeIntradaySession, ...globals })
  vm.runInContext(`${extra}\n${snippets.join('\n')}`, context)
  return context
}

function dashboardPage(clock, names, globals = {}) {
  return page('../views/DashboardView.vue', names, {
    createTrailingRefresh: (read, options) => createTrailingRefresh(read, { ...options, ...clock.options }),
    setInterval: clock.options.setInterval, clearInterval: clock.options.clearInterval,
    ...globals
  }, 'let orderSaveTimer = null, priceStream = null, valuationTimer = null, trendTimer = null, trendResumeSnapshotId = null, statusInFlight = false, statusController = null, rolloverController = null, rolloverAttemptedScope = null;')
}

test('one shared authenticated source, new consumer catchup, reconnect, visibility and final cleanup', async () => {
  const f = fixture(); let a = 0, b = 0, opened = 0, paused = 0, latest
  const stopA = f.stream.subscribe({ onQuote: () => a++, onCatchup: () => opened++, onPause: () => paused++ })
  f.sources[0].open()
  const stopB = f.stream.subscribe({ onQuote: () => b++, onCatchup: () => opened++ })
  assert.equal(opened, 2); assert.equal(f.sources.length, 1)
  f.sources[0].emit(quote()); assert.equal(a, 0); assert.equal(b, 0)
  await f.clock.tick(499); assert.equal(a, 0); assert.equal(b, 0)
  f.sources[0].emit(quote({ price: 111, updatedAt: `${today}T10:00:03` }))
  await f.clock.tick(1); assert.equal(a, 1); assert.equal(b, 1)
  latest = f.stream.quotes()[0]; assert.equal(latest.price, 111)
  f.sources[0].open(); assert.equal(opened, 4)
  f.hide(true); assert.equal(paused, 1); assert.equal(f.sources[0].closeCount, 1)
  f.hide(false); assert.equal(f.sources.length, 2)
  stopA(); assert.equal(f.sources[1].closeCount, 0)
  stopB(); assert.equal(f.sources[1].closeCount, 1); assert.equal(f.events.size, 0); assert.equal(f.stream.quotes().length, 0)
})
test('permanent CLOSED clears pending timer and never rebuilds automatically or on visibility/new active consumer', async () => {
  const f = fixture(); let delivered = 0
  const stop = f.stream.subscribe({ onQuote: () => delivered++ }); f.sources[0].emit(quote()); f.sources[0].fail()
  await f.clock.tick(500); assert.equal(delivered, 0); assert.equal(f.clock.tasks.size, 0)
  f.hide(true); f.hide(false); const stop2 = f.stream.subscribe({})
  assert.equal(f.sources.length, 1); stop(); stop2()
})
test('SSE cache advances immediately while each fixed 500ms window coalesces per symbol without starvation', async () => {
  const clock = new Timers(), f = fixture({ clock, maxQuotes: 10 }), received = []
  const stop = f.stream.subscribe({ onQuote: q => received.push({ at: clock.time, quote: q }) })
  f.sources[0].emit(quote())
  await clock.tick(200)
  f.sources[0].emit(quote({ price: 112, updatedAt: `${today}T10:00:03` }))
  f.sources[0].emit(quote({ market: '台股', stockCode: '2317', price: 90, updatedAt: `${today}T10:00:03` }))
  assert.equal(f.stream.quotes().find(q => q.stockCode === '2330').price, 112, 'canonical cache updates before listeners')
  await clock.tick(299); assert.equal(received.length, 0)
  await clock.tick(1)
  assert.deepEqual(received.map(x => [x.at, x.quote.stockCode, x.quote.price]), [
    [500, '2330', 112], [500, '2317', 90]
  ])

  for (let i = 0; i < 10; i++) {
    f.sources[0].emit(quote({ price: 120 + i, updatedAt: `${today}T10:00:${String(i + 4).padStart(2, '0')}` }))
    await clock.tick(100)
  }
  assert.deepEqual(received.slice(2).map(x => x.at), [1000, 1500])
  assert.equal(received.at(-1).quote.price, 129, 'the final tuple in the last window is delivered')
  stop()
})
test('HTTP overlay and newer cache tuple win over an older pending SSE notification', async () => {
  const clock = new Timers(), f = fixture({ clock }), received = []
  const stop = f.stream.subscribe({ onQuote: q => received.push(q) })
  f.sources[0].emit(quote({ price: 110, updatedAt: `${today}T10:00:02` }))
  const http = quote({ price: 120, updatedAt: `${today}T10:00:04`, source: 'HTTP' })
  f.stream.overlay(http)
  f.sources[0].emit(quote({ price: 115, updatedAt: `${today}T10:00:03` }))
  await clock.tick(500)
  assert.equal(received.length, 1)
  assert.equal(received[0].price, 120)
  assert.equal(received[0].source, 'HTTP')
  stop()
})
test('a reentrant HTTP overlay for a later key is emitted from the latest shared cache tuple', async () => {
  const clock = new Timers(), f = fixture({ clock }), received = []
  const newer = quote({ stockCode: '2317', price: 120, updatedAt: `${today}T10:00:05`, source: 'HTTP' })
  const stop = f.stream.subscribe({ onQuote: q => {
    received.push([q.stockCode, q.price])
    if (q.stockCode === '2330') f.stream.overlay(newer)
  } })
  f.sources[0].emit(quote({ stockCode: '2330' }))
  f.sources[0].emit(quote({ stockCode: '2317', price: 90 }))
  await clock.tick(500)
  assert.deepEqual(received, [['2330', 110], ['2317', 120]])
  stop()
})
test('cache eviction removes pending keys and a flush never broadcasts an evicted tuple', async () => {
  const clock = new Timers(), f = fixture({ clock, maxQuotes: 2 }), received = []
  const stop = f.stream.subscribe({ onQuote: q => received.push(q.stockCode) })
  for (const stockCode of ['1', '2', '3']) f.sources[0].emit(quote({ stockCode }))
  assert.deepEqual(f.stream.quotes().map(q => q.stockCode), ['2', '3'])
  await clock.tick(500)
  assert.deepEqual(received, ['2', '3'])
  stop()
})
test('flush checks live subscriptions and visibility after each listener callback', async () => {
  const clock = new Timers(), f = fixture({ clock })
  let removed = 0, stopB
  const stopA = f.stream.subscribe({ onQuote: () => stopB() })
  stopB = f.stream.subscribe({ onQuote: () => removed++ })
  f.sources[0].emit(quote())
  await clock.tick(500)
  assert.equal(removed, 0, 'a callback cannot deliver to a listener it unsubscribed')
  stopA(); stopB()

  const hiddenClock = new Timers(), hidden = fixture({ clock: hiddenClock })
  let second = 0
  const hideA = hidden.stream.subscribe({ onQuote: () => hidden.hide(true) })
  const hideB = hidden.stream.subscribe({ onQuote: () => second++ })
  hidden.sources[0].emit(quote())
  await hiddenClock.tick(500)
  assert.equal(second, 0, 'a callback that hides the tab stops the current flush')
  assert.equal(hiddenClock.tasks.size, 0)
  hideA(); hideB()
})
test('hidden visibility clears queued notifications and timer; catchup owns recovery', async () => {
  const clock = new Timers(), f = fixture({ clock }); let delivered = 0, catchups = 0
  const stop = f.stream.subscribe({ onQuote: () => delivered++, onCatchup: () => catchups++ })
  f.sources[0].emit(quote())
  f.hide(true)
  assert.equal(clock.tasks.size, 0)
  await clock.tick(500)
  assert.equal(delivered, 0)
  f.hide(false)
  assert.equal(catchups, 1)
  assert.equal(delivered, 0)
  stop()
})
test('closed statuses, market dates, identity, finite tuples, out-of-order SSE and HTTP overlay never regress', () => {
  const current = quote()
  for (const bad of [quote({ quoteStatus: '???' }), quote({ quoteStatus: null }), quote({ price: null }), quote({ price: 'nan' }), quote({ changePercent: 'NaN' }), quote({ price: 0 }), quote({ updatedAt: null }), quote({ tradingDate: yesterday }), older()]) {
    assert.equal(mergeLiveQuote(current, bad), current)
  }
  for (const status of ['CLOSE_PENDING', 'VERIFIED_CLOSE']) {
    const closed = { ...current, quoteStatus: status }; assert.equal(mergeLiveQuote(closed, quote()), closed)
    const noDate = { market: '台股', stockCode: '2330', quoteStatus: status }
    assert.equal(mergeLiveQuote(noDate, quote()), noDate)
    assert.equal(mergeLiveQuote({ ...closed, tradingDate: yesterday }, quote()).price, 110)
    const asOf = { ...closed, tradingDate: undefined, asOfDate: today }; assert.equal(mergeLiveQuote(asOf, quote()), asOf)
  }
  const f = fixture(); const stop = f.stream.subscribe({}); f.sources[0].emit(current)
  assert.equal(f.stream.overlay(older()).price, 110)
  const http = quote({ price: 120, updatedAt: `${today}T10:00:04` })
  f.stream.overlay(http)
  f.sources[0].emit(quote({ price: 115, updatedAt: `${today}T10:00:03` }))
  assert.equal(f.stream.overlay(older()).price, 120)
  for (let i = 0; i < 8; i++) f.sources[0].emit(quote({ stockCode: String(i) }))
  assert.equal(f.stream.quotes().length, 3); stop()
})
test('throttle does not starve under continuous ticks and final tick gets a bounded trailing read', async () => {
  const clock = new Timers(), reads = []
  const scheduler = createTrailingRefresh(() => reads.push(clock.time), { ...clock.options, delay: 300, interval: 1000, tail: true })
  for (let i = 0; i < 40; i++) { scheduler.request(); await clock.tick(50) }
  assert.ok(reads.length >= 2)
  await clock.tick(4000)
  assert.equal(clock.tasks.size, 0)
  for (let i = 1; i < reads.length; i++) assert.ok(reads[i] - reads[i - 1] >= 1000)
  assert.ok(reads.at(-1) > 2000)
  scheduler.dispose()
})
test('in-flight reads never overlap, pending survives, cancel invalidates trailing work', async () => {
  const clock = new Timers(), gate = deferred(); let reads = 0
  const scheduler = createTrailingRefresh(() => { reads++; return reads === 1 ? gate.promise : null }, { ...clock.options, delay: 300, interval: 1000, tail: true })
  scheduler.request(); await clock.tick(300); scheduler.request(); await clock.tick(4000); assert.equal(reads, 1)
  scheduler.cancel(); gate.resolve(); await flush(); assert.equal(clock.tasks.size, 0)
  scheduler.request(); await clock.tick(300); assert.equal(reads, 2)
  scheduler.dispose(); await clock.tick(5000); assert.equal(reads, 2)
})

test('Dashboard live eligibility uses selected/latest identity and Taipei-or-market dates through DST', () => {
  const crossMidnight = new Date('2026-10-29T16:16:00Z')
  const snapshot = { id: 15, snapshotDate: '2026-10-30' }
  const live = { snapshotId: 15, snapshotDate: '2026-10-30' }
  assert.equal(isDashboardLivePriceEligible(snapshot, live, 15, 15, '美股', crossMidnight), true)
  assert.equal(isDashboardLivePriceEligible(snapshot, live, 15, 15, '台股', crossMidnight), true)
  assert.equal(isDashboardLivePriceEligible(snapshot, live, 15, 15, '英股', crossMidnight), true)
  assert.equal(isDashboardLivePriceEligible(snapshot, live, 14, 15, '美股', crossMidnight), false)
  assert.equal(isDashboardLivePriceEligible({ ...snapshot, id: 14 }, live, 15, 15, '美股', crossMidnight), false)
  assert.equal(isDashboardLivePriceEligible(snapshot, { ...live, snapshotId: null }, 15, 15, '美股', crossMidnight), false)
  assert.equal(isDashboardLivePriceEligible(snapshot, { ...live, snapshotDate: '2026-10-29' }, 15, 15, '美股', crossMidnight), false)
  assert.equal(isDashboardLivePriceEligible({ ...snapshot, snapshotDate: '2026-10-31' }, { ...live, snapshotDate: '2026-10-31' }, 15, 15, '美股', crossMidnight), false)
  assert.equal(isDashboardLivePriceEligible(snapshot, live, 15, 15, 'unknown', crossMidnight), false)
  assert.equal(dashboardLiveIdentityMatches(snapshot, live, 15, 15), true)

  const winter = new Date('2026-01-15T16:16:00Z')
  const winterUs = { id: 15, snapshotDate: '2026-01-15' }
  const winterLive = { snapshotId: 15, snapshotDate: '2026-01-15' }
  assert.equal(isDashboardLivePriceEligible(winterUs, winterLive, 15, 15, '美股', winter), true)
  assert.equal(isDashboardLivePriceEligible(winterUs, winterLive, 15, 15, '英股', winter), true)
  assert.equal(isDashboardLivePriceEligible(winterUs, winterLive, 15, 15, '台股', winter), false)

  const summer = new Date('2026-07-15T16:16:00Z')
  const summerUs = { id: 15, snapshotDate: '2026-07-15' }
  const summerLive = { snapshotId: 15, snapshotDate: '2026-07-15' }
  assert.equal(isDashboardLivePriceEligible(summerUs, summerLive, 15, 15, '美股', summer), true)
  assert.equal(isDashboardLivePriceEligible(summerUs, summerLive, 15, 15, '英股', summer), true)
  assert.equal(isDashboardLivePriceEligible(summerUs, summerLive, 15, 15, '台股', summer), false)
})

test('Dashboard rollover only accepts a same-ID forward move to Taipei today', () => {
  const now = new Date('2026-10-29T16:16:00Z')
  const previous = { id: 15, snapshotDate: '2026-10-29' }
  const today = { snapshotId: 15, snapshotDate: '2026-10-30' }
  assert.equal(isDashboardSnapshotRollover(previous, today, 15, 15, now), true)
  assert.equal(isDashboardSnapshotRollover({ ...previous, snapshotDate: '2026-10-31' }, today, 15, 15, now), false)
  assert.equal(isDashboardSnapshotRollover({ ...previous, id: 14 }, today, 15, 15, now), false)
  assert.equal(isDashboardSnapshotRollover(previous, { ...today, snapshotId: 14 }, 15, 15, now), false)
  assert.equal(isDashboardSnapshotRollover(previous, today, 14, 15, now), false)
  assert.equal(isDashboardSnapshotRollover({ ...previous, snapshotDate: '2026-10-30' }, today, 15, 15, now), false)
})

function usLiveQuote(stockCode, price, updatedAt, overrides = {}) {
  return { market: '美股', stockCode, tradingDate: '2026-10-29', quoteStatus: 'LIVE', price,
    priceChange: 1, changePercent: 0.2, updatedAt, source: 'NASDAQ', ...overrides }
}

test('Dashboard real SFC handler uses each panel identity, displays first US tuples, and accepts later SSE', () => {
  const f = fixture(); const stop = f.stream.subscribe({})
  const snapshot = { id: 15, snapshotDate: '2026-10-30' }
  const liveAssets = { snapshotId: 15, snapshotDate: '2026-10-30' }
  const panels = Object.fromEntries(['kpis', 'allocation', 'stock-values', 'holdings'].map(panel => [panel, {
    snapshot, liveAssets: panel === 'holdings' ? { snapshotId: 14, snapshotDate: '2026-10-30' } : liveAssets
  }]))
  const rows = {
    GOOGL: usLiveQuote('GOOGL', 285.17, '2026-10-30T00:16:00+08:00'),
    VOO: usLiveQuote('VOO', 706.935, '2026-10-30T00:16:00+08:00'),
    VT: usLiveQuote('VT', 157.885, '2026-10-30T00:16:00+08:00')
  }
  const maps = Object.fromEntries(Object.keys(panels).map(panel => [panel, Object.fromEntries(
    Object.entries(rows).map(([symbol, row]) => [`美股_${symbol}`, { ...row }])
  )]))
  const crossNow = new Date('2026-10-29T16:16:00Z')
  const eligible = (...args) => isDashboardLivePriceEligible(...args, crossNow)
  let refreshes = 0
  const ctx = page('../views/DashboardView.vue', ['applyLivePrice', 'canOverlayStreamQuote', 'priceMap', 'getRealtimePrice'], {
    livePrices: maps, livePriceStream: f.stream, valuationRefresh: { request: () => refreshes++ },
    panelData: panel => panels[panel], selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] },
    shouldApplyLive: (market, base, assets) => eligible(base, assets, 15, 15, market),
    isDashboardLivePriceEligible: eligible,
    marketToday: market => market === '美股' ? '2026-10-29' : '2026-10-30',
    isAcceptedTodayQuote: (quote, day) => quote.tradingDate === day && ['LIVE', 'VERIFIED_CLOSE'].includes(quote.quoteStatus),
    mergeLiveQuote: (current, incoming) => mergeLiveQuote(current, incoming, '2026-10-29'),
    refreshPanelForLive: () => assert.fail('no projection retry expected for a valid tuple')
  })

  for (const [symbol, price] of [['GOOGL', 285.17], ['VOO', 706.935], ['VT', 157.885]]) {
    const quoteForPanel = ctx.getRealtimePrice({ market: '美股', stockCode: symbol }, maps.kpis, snapshot, liveAssets)
    assert.equal(quoteForPanel.price, price)
    assert.equal(quoteForPanel.priceChange, 1)
  }
  const first = usLiveQuote('GOOGL', 285.25, '2026-10-30T00:18:00+08:00')
  ctx.applyLivePrice(first)
  for (const panel of ['kpis', 'allocation', 'stock-values']) assert.equal(maps[panel]['美股_GOOGL'].price, 285.25)
  assert.equal(maps.holdings['美股_GOOGL'].price, 285.17)
  assert.equal(ctx.getRealtimePrice({ market: '美股', stockCode: 'GOOGL' }, maps.holdings, snapshot, panels.holdings.liveAssets), null)

  panels.holdings.liveAssets = liveAssets
  ctx.applyLivePrice(usLiveQuote('GOOGL', 285.31, '2026-10-30T00:19:00+08:00'))
  assert.equal(maps.holdings['美股_GOOGL'].price, 285.31)
  ctx.applyLivePrice(usLiveQuote('GOOGL', 1, '2026-10-30T00:17:00+08:00'))
  for (const map of Object.values(maps)) assert.equal(map['美股_GOOGL'].price, 285.31)
  assert.equal(ctx.priceMap([rows.GOOGL])['美股_GOOGL'].price, 285.17)
  assert.equal(refreshes, 2)
  stop()
})

test('Dashboard real priceMap cannot poison shared stream with a future frozen row before true US BFF and SSE tuples', () => {
  const f = fixture({ todayForMarket: market => market === '美股' ? '2026-10-29' : '2026-10-30' })
  const stop = f.stream.subscribe({})
  const ctx = page('../views/DashboardView.vue', ['canOverlayStreamQuote', 'priceMap'], {
    livePriceStream: f.stream, marketToday: market => market === '美股' ? '2026-10-29' : '2026-10-30'
  })
  const frozenFuture = usLiveQuote('GOOGL', 324.81, '2026-10-30T00:16:00+08:00', { tradingDate: '2026-10-30' })
  assert.equal(ctx.priceMap([frozenFuture])['美股_GOOGL'].price, 324.81)
  assert.equal(f.stream.quotes().length, 0)

  const bffTuple = usLiveQuote('GOOGL', 285.17, '2026-10-30T00:16:00+08:00')
  assert.equal(ctx.priceMap([bffTuple])['美股_GOOGL'].price, 285.17)
  assert.equal(f.stream.quotes()[0].tradingDate, '2026-10-29')
  f.sources[0].emit(usLiveQuote('GOOGL', 285.25, '2026-10-30T00:18:00+08:00'))
  assert.equal(f.stream.quotes()[0].price, 285.25)
  assert.equal(ctx.priceMap([bffTuple])['美股_GOOGL'].price, 285.25)
  assert.equal(ctx.canOverlayStreamQuote({ ...bffTuple, quoteStatus: 'PREVIOUS_CLOSE' }), false)
  assert.equal(ctx.canOverlayStreamQuote({ ...bffTuple, quoteStatus: null }), false)
  assert.equal(ctx.canOverlayStreamQuote({ ...bffTuple, quoteStatus: 'CLOSE_PENDING', price: null }), true)
  stop()
})

test('Dashboard real overlay receives panel-local snapshot/liveAssets and stays frozen for historical or invalid IDs', () => {
  const now = new Date('2026-10-29T16:16:00Z')
  const snapshot = { id: 15, snapshotDate: '2026-10-30', totalDeposit: 5, totalFundValue: 0 }
  const live = { snapshotId: 15, snapshotDate: '2026-10-30', liveTotalAssets: 300,
    stocks: [{ market: '美股', stockCode: 'GOOGL', liveValue: 285.17 }] }
  const quoteMap = { '美股_GOOGL': usLiveQuote('GOOGL', 285.17, '2026-10-30T00:16:00+08:00') }
  const eligible = (...args) => isDashboardLivePriceEligible(...args, now)
  const ctx = page('../views/DashboardView.vue', [
    'shouldApplyLive', 'getRealtimePrice', 'overlayLivePrice'
  ], {
    heldLiveValue,
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] },
    isDashboardLivePriceEligible: eligible, dashboardLiveIdentityMatches: (...args) => dashboardLiveIdentityMatches(...args),
    marketToday: market => market === '美股' ? '2026-10-29' : '2026-10-30',
    isAcceptedTodayQuote: (quote, day) => quote.tradingDate === day && ['LIVE', 'VERIFIED_CLOSE'].includes(quote.quoteStatus)
  })
  const stock = { market: '美股', stockCode: 'GOOGL', shares: 1, currentValue: 100, investmentCost: 80,
    dividendRate: 0, estimatedDividend: 0, stockPrice: 100 }
  const overlay = ctx.overlayLivePrice(stock, snapshot, live, quoteMap)
  assert.equal(overlay.currentValue, 285.17)
  assert.equal(overlay.stockPrice, 285.17)
  // 含出借的合併列：現股市值只放大一次，成本已是總持有。
  const held = ctx.overlayLivePrice({ ...stock, shares: 2, cashShares: 1, lentShares: 1, investmentCost: 160 },
    snapshot, live, quoteMap)
  assert.equal(held.currentValue, 570.34)
  assert.ok(Math.abs(held.profit - 410.34) < 1e-9)
  const historical = ctx.overlayLivePrice(stock, { ...snapshot, snapshotDate: '2026-10-28' }, live, quoteMap)
  assert.equal(historical.currentValue, 100)
  const wrongId = ctx.overlayLivePrice(stock, snapshot, { ...live, snapshotId: 14 }, quoteMap)
  assert.equal(wrongId.currentValue, 100)
})

test('Dashboard holdings price cell keeps price/change tuple together when live-assets is unavailable', () => {
  const snapshot = { id: 15, snapshotDate: '2026-10-30' }
  const assets = { snapshotId: 15, snapshotDate: '2026-10-30' }
  const quoteMap = { '美股_GOOGL': usLiveQuote('GOOGL', 285.17, '2026-10-30T00:16:00+08:00') }
  const eligible = (...args) => isDashboardLivePriceEligible(...args, new Date('2026-10-29T16:16:00Z'))
  const holdingPayload = { value: { snapshot, liveAssets: null } }
  const ctx = page('../views/DashboardView.vue', ['shouldApplyLive', 'getRealtimePrice', 'getPriceCell'], {
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, holdingPayload,
    livePrices: { holdings: quoteMap }, isDashboardLivePriceEligible: eligible,
    marketToday: market => market === '美股' ? '2026-10-29' : '2026-10-30',
    isAcceptedTodayQuote: (quote, day) => quote.tradingDate === day && ['LIVE', 'VERIFIED_CLOSE'].includes(quote.quoteStatus),
    isRowClosePending: () => false
  })
  const row = { market: '美股', stockCode: 'GOOGL', stockPrice: 324.81 }
  const frozen = ctx.getPriceCell(row)
  assert.equal(frozen.price, 324.81)
  assert.equal(frozen.priceChange, null)
  assert.equal(frozen.changePercent, null)
  holdingPayload.value.liveAssets = assets
  const live = ctx.getPriceCell(row)
  assert.equal(live.price, 285.17)
  assert.equal(live.priceChange, 1)
  assert.equal(live.changePercent, 0.2)
})

test('Dashboard rollover SFC reload is bounded and late metadata cannot jump away from historical selection', async () => {
  const original = { id: 15, snapshotDate: '2026-10-29' }, refreshed = { id: 15, snapshotDate: '2026-10-30' }
  const gate = deferred(), calls = [], selections = []
  const snapshots = { value: [original] }, selectedSnapshotId = { value: 15 }
  const ctx = page('../views/DashboardView.vue', ['refreshLatestSnapshotForRollover', 'onSnapshotChange'], {
    isMounted: true, snapshots, selectedSnapshotId, allocationTab: { value: 'category' },
    bffApi: { dashboard: { snapshots: options => { calls.push(options); return gate.promise } } },
    panelLoader: { select: id => { selections.push(id); return Promise.resolve() } }
  }, 'let rolloverController = null, rolloverAttemptedScope = null, statusController = null, trendResumeSnapshotId = null, orderSaveTimer = null;')
  const first = ctx.refreshLatestSnapshotForRollover(15, '2026-10-30')
  ctx.refreshLatestSnapshotForRollover(15, '2026-10-30')
  assert.equal(calls.length, 1)
  ctx.onSnapshotChange(14)
  gate.resolve([refreshed, { id: 14, snapshotDate: '2026-10-29' }])
  await first
  assert.deepEqual(snapshots.value, [original])
  assert.deepEqual(selections, [14])
  assert.equal(calls[0].signal.aborted, true)
})

test('Dashboard SFC shares quote, catchup and five-second valuation triggers while trend stays independent at sixty seconds', async () => {
  const clock = new Timers(), streamFixture = fixture({ clock }), firstRead = deferred(), realtimeStarts = [], trendStarts = []
  const snapshot = { id: 15, snapshotDate: today }, liveAssets = { snapshotId: 15, snapshotDate: today }
  const panelNames = ['kpis', 'allocation', 'stock-values', 'holdings', 'trend']
  const panels = Object.fromEntries(panelNames.map((panel, i) => [panel, {
    data: { data: { snapshot, liveAssets, marketStatus: {} }, history: [] }, generation: i + 1,
    loading: false, context: panel === 'allocation' ? { tab: 'category' } : {}
  }]))
  const livePrices = Object.fromEntries(['kpis', 'allocation', 'stock-values', 'holdings'].map(panel => [panel, { '台股_2330': older() }]))
  let activeRealtime = 0, maxActiveRealtime = 0
  const ctx = dashboardPage(clock, [
    'valuationRefresh', 'trendRefresh', 'startBackgroundTimers', 'pauseBackgroundReads', 'resumeBackgroundReads',
    'refreshTrend', 'refreshMarketStatus', 'applyLivePrice', 'openPriceStream'
  ], {
    isMounted: true, livePriceStream: streamFixture.stream, livePrices, panels,
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, latest: { value: snapshot },
    livePanelRefreshScope: new Map(), allocationTab: { value: 'category' },
    panelData: panel => panels[panel]?.data?.data ?? null,
    panelLoader: {
      update: () => true,
      cancel: () => true,
      run(panel) { if (panel === 'trend') trendStarts.push(clock.time); return Promise.resolve(null) }
    },
    bffApi: { dashboard: { realtime() {
      realtimeStarts.push(clock.time)
      activeRealtime++; maxActiveRealtime = Math.max(maxActiveRealtime, activeRealtime)
      const result = realtimeStarts.length === 1 ? firstRead.promise : Promise.resolve({})
      return result.finally(() => { activeRealtime-- })
    } } },
    isDashboardLivePriceEligible: () => true,
    dashboardLiveIdentityMatches: () => false,
    isDashboardSnapshotRollover: () => false,
    refreshLatestSnapshotForRollover: () => assert.fail('no rollover expected')
  })

  ctx.openPriceStream()
  streamFixture.sources[0].open()
  await clock.tick(0)
  assert.deepEqual(realtimeStarts, [0])
  assert.deepEqual(trendStarts, [0])

  streamFixture.sources[0].emit(quote({ price: 111, updatedAt: `${today}T10:00:03` }))
  await clock.tick(500)
  await clock.tick(4500)
  assert.deepEqual(realtimeStarts, [0], 'SSE and the five-second tick leave one pending request while busy')
  assert.deepEqual(trendStarts, [0], 'SSE and valuation do not read trend')
  firstRead.resolve({})
  await flush()
  await clock.tick(0)
  assert.deepEqual(realtimeStarts, [0, 5000])
  assert.equal(maxActiveRealtime, 1)
  await clock.tick(55000)
  assert.equal(trendStarts.at(-1), 60000, 'the independent trend period fires at sixty seconds')
  assert.deepEqual(trendStarts, [0, 60000])
  assert.ok(realtimeStarts.every((at, i) => i === 0 || at - realtimeStarts[i - 1] >= 5000))

  streamFixture.hide(true)
  assert.equal(clock.intervalCount(), 0, 'hidden cleanup stops both interval timers')
  assert.equal(clock.tasks.size, 0)
})

test('Dashboard hidden initial trend read resumes once and a late abort-ignoring response is fenced', async () => {
  const clock = new Timers(), f = fixture({ clock }), requests = []
  const loader = createDashboardPanelLoader({
    panelNames: ['trend'],
    request(_panel, request) { const d = deferred(); requests.push({ ...d, request }); return d.promise }
  })
  const initial = loader.select(15)
  const snapshot = { id: 15, snapshotDate: today }
  const ctx = dashboardPage(clock, [
    'valuationRefresh', 'trendRefresh', 'startBackgroundTimers', 'pauseBackgroundReads', 'resumeBackgroundReads',
    'refreshTrend', 'refreshMarketStatus', 'applyLivePrice', 'openPriceStream'
  ], {
    isMounted: true, livePriceStream: f.stream, livePrices: {}, panels: loader.states, panelLoader: loader,
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, latest: { value: snapshot },
    bffApi: { dashboard: { realtime: async () => ({}) } },
    isDashboardSnapshotRollover: () => false,
    panelData: panel => loader.states[panel]?.data?.data ?? null
  })

  ctx.openPriceStream()
  f.hide(true)
  assert.equal(requests[0].request.signal.aborted, true)
  assert.equal(loader.states.trend.loading, false)
  f.hide(false)
  assert.equal(requests.length, 2, 'visible catchup makes exactly one initial retry for the cancelled read')
  assert.equal(loader.states.trend.loading, true)

  requests[0].resolve({ data: { snapshot } })
  await initial
  assert.equal(loader.states.trend.data, null)
  assert.equal(loader.states.trend.loading, true)
  requests[1].resolve({ data: { snapshot, history: [{ id: 'visible' }] } })
  await flush()
  assert.equal(loader.states.trend.data.data.history[0].id, 'visible')
  assert.equal(requests.length, 2)
  f.hide(true)
  assert.equal(clock.intervalCount(), 0)
})

test('Dashboard manual snapshot selection clears a hidden trend resume scope and still loads every panel', async () => {
  const clock = new Timers(), f = fixture({ clock }), requests = []
  const loader = createDashboardPanelLoader({
    panelNames: ['kpis', 'trend'],
    request(panel, request) { const d = deferred(); requests.push({ panel, ...d, request }); return d.promise }
  })
  const initial = loader.select(15)
  const snapshot = { id: 15, snapshotDate: today }, selectedSnapshotId = { value: 15 }
  const ctx = dashboardPage(clock, [
    'valuationRefresh', 'trendRefresh', 'startBackgroundTimers', 'pauseBackgroundReads', 'resumeBackgroundReads',
    'refreshTrend', 'refreshMarketStatus', 'applyLivePrice', 'openPriceStream', 'onSnapshotChange'
  ], {
    isMounted: true, livePriceStream: f.stream, livePrices: {}, panels: loader.states, panelLoader: loader,
    selectedSnapshotId, snapshots: { value: [snapshot] }, latest: { value: snapshot }, allocationTab: { value: 'category' },
    bffApi: { dashboard: { realtime: async () => ({}) } },
    isDashboardSnapshotRollover: () => false,
    panelData: panel => loader.states[panel]?.data?.data ?? null
  })
  ctx.openPriceStream()
  f.hide(true)
  assert.equal(requests[1].request.signal.aborted, true)
  ctx.onSnapshotChange(14)
  assert.deepEqual(requests.slice(2).map(item => [item.panel, item.request.snapshotId]), [['kpis', 14], ['trend', 14]])
  f.hide(false)
  assert.equal(requests.length, 4, 'catchup does not retry the new snapshot a second time')

  requests[3].resolve({ snapshotId: 14, data: { snapshot: { id: 14 } } })
  requests[2].resolve({ snapshotId: 14, data: { snapshot: { id: 14 } } })
  await flush()
  requests[0].resolve({ snapshotId: 15, data: { snapshot } })
  requests[1].resolve({ snapshotId: 15, data: { snapshot } })
  await initial
  assert.equal(loader.states.trend.data.snapshotId, 14, 'the old snapshot response cannot replace the manual selection')
  f.hide(true)
})

test('Dashboard ordinary first-trend errors wait for user retry instead of visibility retry', async () => {
  const clock = new Timers(), f = fixture({ clock }); let calls = 0
  const loader = createDashboardPanelLoader({ panelNames: ['trend'], request: async () => { calls++; throw new Error('offline') } })
  await loader.select(15)
  assert.match(loader.states.trend.error.message, /offline/)
  const snapshot = { id: 15, snapshotDate: today }
  const ctx = dashboardPage(clock, [
    'valuationRefresh', 'trendRefresh', 'startBackgroundTimers', 'pauseBackgroundReads', 'resumeBackgroundReads',
    'refreshTrend', 'refreshMarketStatus', 'applyLivePrice', 'openPriceStream'
  ], {
    isMounted: true, livePriceStream: f.stream, livePrices: {}, panels: loader.states, panelLoader: loader,
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, latest: { value: snapshot },
    bffApi: { dashboard: { realtime: async () => ({}) } },
    isDashboardSnapshotRollover: () => false,
    panelData: panel => loader.states[panel]?.data?.data ?? null
  })
  ctx.openPriceStream(); f.hide(true); f.hide(false)
  await flush()
  assert.equal(calls, 1, 'ordinary errors are not retried without user action')
  f.hide(true)
})

function lendingEditor(data, update = async () => {}, preview = async () => ({ combinedShares: 0 })) {
  const props = { snapshotId: 15, data }
  const calls = []
  const refs = Object.fromEntries(Object.entries({ confirmation: null, editingExisting: false, saving: false, brokerId: null,
    stockCode: '', lentShares: null, undeductedShares: 0, visible: false, errorMessage: '' }).map(([key, value]) => [key, ref(value)]))
  const previews = [], scope = effectScope()
  const ctx = scope.run(() => page('../components/DashboardFubonLentHoldings.vue', [
    'positions', 'positionKey', 'canUpdate', 'brokers', 'brokerName', 'choices', 'selectedChoice', 'referenceCashShares',
    'undeductedLimit', 'validShares', 'validAmounts', 'preview', 'usesSnapshotCash', 'canSave',
    'openForm', 'loadAmounts', 'resetBroker', 'resetAmount', 'save'
  ], {
    computed, props, active: true, conflictRequest: null, ...refs, emit: () => {}, useLentSharesPreview,
    bffApi: { dashboard: {
      previewFubonLentHolding(id, draft, { signal }) {
        previews.push({ id, draft: JSON.parse(JSON.stringify(draft)), signal })
        return preview(previews.length)
      },
      async updateFubonLentHolding(id, request) { calls.push([id, JSON.parse(JSON.stringify(request))]); await update(calls.length) },
      async fubonLentHoldings() { return props.data }
    } }
  }))
  const read = name => vm.runInContext(`${name}.value`, ctx)
  return { ctx, props, calls, previews, scope, read, ...refs,
    pick(broker, code) { refs.brokerId.value = broker; ctx.resetBroker(); ctx.resetAmount(code) } }
}
const lendingBrokers = [{ id: 1, displayName: '富邦證券' }, { id: 2, displayName: '測試乙證券' }]

test('Lending editor retains a cleared record revision and refreshes its frozen confirmation basis on conflict', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const initial = { brokerId: 1, stockCode: '00719B', currentCashShares: 2400, lentShares: 0, undeductedShares: 0, revision: 7 }
  const changed = { ...initial, currentCashShares: 2600, revision: 9 }
  const e = lendingEditor({ editable: true, brokers: lendingBrokers, displayPositions: [], confirmationChoices: [initial] },
    async count => { if (count === 1) throw { response: { status: 409 } } })
  e.ctx.openForm()
  e.pick(1, initial.stockCode)
  assert.equal(e.lentShares.value, 0)
  e.props.data = { ...e.props.data, confirmationChoices: [changed] }
  e.lentShares.value = 500
  e.undeductedShares.value = 300
  await e.ctx.save()
  assert.match(e.errorMessage.value, /重新核對/)
  assert.deepEqual([e.lentShares.value, e.undeductedShares.value], [0, 0], 'a conflicted quantity is not resubmitted automatically')
  e.lentShares.value = 400
  e.undeductedShares.value = 100
  await e.ctx.save()
  assert.equal(e.visible.value, false)
  assert.deepEqual(e.calls, [
    [15, { brokerId: 1, stockCode: '00719B', lentShares: 500, undeductedShares: 300, expectedCashShares: 2400, expectedRevision: 7 }],
    [15, { brokerId: 1, stockCode: '00719B', lentShares: 400, undeductedShares: 100, expectedCashShares: 2600, expectedRevision: 9 }]
  ])
})

test('Lending editor takes cash, revision and amounts from the selected broker and resets them when switching', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const e = lendingEditor({ editable: true, brokers: lendingBrokers, confirmationChoices: [
    { brokerId: 1, stockCode: '00001B', currentCashShares: 2000, lentShares: 300, undeductedShares: 200, revision: 4 },
    { brokerId: 2, stockCode: '00001B', currentCashShares: 700, revision: null },
    { brokerId: 2, stockCode: '00002B', currentCashShares: 50, revision: null }
  ], displayPositions: [{ brokerId: 1, stockCode: '00001B' }, { brokerId: 3, stockCode: '00001B' }] })
  const [active, disabled] = e.props.data.displayPositions
  assert.deepEqual([active, disabled].map(e.ctx.canUpdate ?? vm.runInContext('canUpdate', e.ctx)), [true, false])
  assert.notEqual(vm.runInContext('positionKey', e.ctx)(active), vm.runInContext('positionKey', e.ctx)(disabled))

  e.ctx.openForm(active)
  assert.equal(e.editingExisting.value, true)
  assert.deepEqual([e.lentShares.value, e.undeductedShares.value], [300, 200])
  assert.equal(e.read('usesSnapshotCash'), false)

  e.ctx.openForm()
  assert.equal(e.read('canSave'), false)
  e.pick(1, '00001B')
  e.errorMessage.value = '舊錯誤'
  e.brokerId.value = 2
  e.ctx.resetBroker()
  assert.deepEqual([e.stockCode.value, e.lentShares.value, e.undeductedShares.value, e.errorMessage.value], ['', null, 0, ''])
  assert.deepEqual(Array.from(e.read('choices'), row => row.stockCode), ['00001B', '00002B'])
  e.ctx.resetAmount(' 00001b ')
  assert.equal(e.read('referenceCashShares'), 700)
  assert.equal(e.read('usesSnapshotCash'), true)

  for (const [lent, undeducted, valid] of [[300, 0, true], [300, 300, true], [900, 700, true], [300, 301, false],
    [900, 701, false], [300, -1, false], [300, 1.5, false], [300, null, false], [null, 0, false]]) {
    e.lentShares.value = lent
    e.undeductedShares.value = undeducted
    assert.equal(e.read('preview')?.pending ?? false, valid, `${lent}/${undeducted}`)
    assert.equal(e.read('canSave'), valid)
  }
  e.lentShares.value = e.undeductedShares.value = 300
  e.ctx.resetAmount('00002B')
  assert.deepEqual([e.lentShares.value, e.undeductedShares.value], [null, 0])
  e.ctx.resetAmount('00001B')
  e.lentShares.value = e.undeductedShares.value = 300
  await e.ctx.save()
  assert.deepEqual(e.calls, [[15, { brokerId: 2, stockCode: '00001B', lentShares: 300, undeductedShares: 300,
    expectedCashShares: 700, expectedRevision: 0 }]])
})

test('Lending editor shows only the latest BFF total, never blocks saving and stops when closed or unmounted', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const pending = []
  const e = lendingEditor({ editable: true, brokers: lendingBrokers, displayPositions: [], confirmationChoices: [
    { brokerId: 1, stockCode: '00001B', currentCashShares: 2000, lentShares: 300, undeductedShares: 200, revision: 4 }
  ] }, undefined, () => new Promise((resolve, reject) => pending.push({ resolve, reject })))
  t.after(() => e.scope.stop())
  const tick = async () => { t.mock.timers.tick(150); await flush() }
  const shown = () => JSON.parse(JSON.stringify(e.read('preview')))
  const open = () => e.ctx.openForm({ brokerId: 1, stockCode: '00001B' })
  open()
  e.lentShares.value = 310
  e.lentShares.value = 320
  await tick()
  assert.deepEqual(e.previews.map(call => [call.id, call.draft]),
    [[15, { currentCashShares: 2000, lentShares: 320, undeductedShares: 200 }]], '連續輸入只送最後一次')
  pending[0].resolve({ combinedShares: 7777 })
  await flush()
  assert.deepEqual(shown(), { combinedShares: 7777 }, '採用 BFF 結果，前端不自行計算')

  e.lentShares.value = 400
  assert.deepEqual(shown(), { pending: true })
  await tick()
  e.undeductedShares.value = 100
  assert.equal(e.previews[1].signal.aborted, true)
  await tick()
  pending[2].resolve({ combinedShares: 2300 })
  await flush()
  pending[1].resolve({ combinedShares: 1 })
  await flush()
  assert.deepEqual(shown(), { combinedShares: 2300 }, '舊回應不得蓋過新草稿')

  e.lentShares.value = 500
  await tick()
  pending[3].reject(Error('offline'))
  await flush()
  assert.deepEqual(shown(), { failed: true })
  assert.equal(e.read('canSave'), true)
  await e.ctx.save()
  assert.equal(e.calls.length, 1)
  assert.equal(e.visible.value, false)
  assert.equal(e.read('preview'), null)

  open()
  e.visible.value = false
  await tick()
  assert.equal(e.previews.length, 4, '關閉後不再請求')
  open()
  await tick()
  e.ctx.resetBroker()
  assert.equal(e.previews[4].signal.aborted, true)
  assert.equal(e.read('preview'), null)
  open()
  await tick()
  e.scope.stop()
  assert.equal(e.previews[5].signal.aborted, true, '卸載時取消在途請求')
})

test('Lending table labels included shares without a missing-price warning and offers the whole-loan shortcut', () => {
  const { template } = parse(readFileSync(new URL('../components/DashboardFubonLentHoldings.vue', import.meta.url), 'utf8')).descriptor
  for (const text of ['出借部位', '券商現股', '該券商合計持有', '已含於現股', '股尚未從現股扣除', '未還出借總股數', '其中尚未從現股扣除',
    '庫存仍包含已借出的股數時填寫，現股扣除後系統會自動改算', '@click="undeductedShares = lentShares">全部尚未扣除',
    'row.estimatedValue == null && !row.cashIncluded']) assert.ok(template.content.includes(text), text)
  assert.doesNotMatch(template.content, /富邦/)
})

test('Dashboard KPI and category use the BFF cash summary even when broker quotes differ, with lending taking priority', () => {
  const hoveredHistoryDate = ref(null)
  const snapshot = { id: 15, snapshotDate: today, totalDeposit: 200, totalFundValue: 300,
    totalAssets: 3800, totalStockValue: 3300, estimatedAnnualDividend: 192.5 }
  const cashSummary = { basis: 'LIVE', totalAssets: 3850.25, totalStockValue: 3350,
    totalTwStockValue: 1050, totalUsStockValue: 2000, totalUkStockValue: 300 }
  const kpiPayload = ref({ snapshot, cashSummary, liveAssets: { liveTotalAssets: 9999 },
    mergedStocks: [{ market: '台股', currentValue: 8000 }] })
  const allocationPayload = ref({ snapshot, cashSummary })
  const ctx = page('../views/DashboardView.vue', ['pieOption', 'kpiCards'], {
    computed, hoveredHistoryDate, latest: ref(snapshot), kpiPayload, allocationPayload, filteredHistory: ref([]),
    formatCurrency: v => v,
    categoryHistory: ref([
      { snapshotDate: today, totalTwdDeposit: 160, totalUsdDeposit: 40, totalTwStockValue: 902,
        totalUsStockValue: 903, totalUkStockValue: 904, totalFundValue: 300 },
      { snapshotDate: yesterday, totalUsStockValue: 25 }
    ])
  })
  const pieValues = () => JSON.parse(JSON.stringify(vm.runInContext(
    'pieOption.value.series[0].data.map(({ name, value }) => [name, value])', ctx
  )))
  const cards = () => vm.runInContext('kpiCards.value', ctx)
  assert.equal(cards()[0].value, 3850.25)
  assert.equal(cards()[4].sub, '殖利率 5.00%')
  assert.deepEqual(pieValues(), [
    ['台幣存款', 160], ['美元存款', 40], ['台股', 1050], ['美股', 2000], ['英股', 300], ['信託基金', 300]
  ])
  kpiPayload.value.lentAdjustment = { totalAssets: 4200 }
  allocationPayload.value.selectedAssetClass = { totalTwdDeposit: 400, totalUsdDeposit: 100, totalFundValue: 70 }
  allocationPayload.value.lentAdjustment = { twStockValue: 660, usStockValue: 310, ukStockValue: 40 }
  assert.equal(cards()[0].value, 4200)
  assert.equal(cards()[0].sub, '含出借快照市值')
  assert.deepEqual(pieValues(), [
    ['台幣存款', 400], ['美元存款', 100], ['台股', 660], ['美股', 310], ['英股', 40], ['信託基金', 70]
  ])
  hoveredHistoryDate.value = yesterday
  assert.deepEqual(pieValues(), [['美股', 25]])
})

// Task 682、728：趨勢圖例直接讀 BFF 選取列（已含確認出借），說明只依該列 lentValue／lentWarning。
test('Dashboard trend legend and lending note both follow the selected BFF row', () => {
  const hoveredHistoryDate = ref(null)
  const latest = ref({ id: 15, snapshotDate: today })
  const lentRow = { id: 15, snapshotDate: today, totalAssets: 4200, totalDeposit: 200, totalFundValue: 300,
    totalStockValue: 3700, lentValue: 400 }
  const trendPayload = ref({ history: [{ id: 14, snapshotDate: yesterday, totalAssets: 4000, totalDeposit: 100,
    totalFundValue: 300, totalStockValue: 3600 }, lentRow] })
  const ctx = page('../views/DashboardView.vue', ['pieDate', 'trendLentNote', 'trendLegendItems'], {
    computed, hoveredHistoryDate, latest, trendPayload
  })
  const legend = () => JSON.parse(JSON.stringify(vm.runInContext(
    'trendLegendItems.value.map(({ name, value }) => [name, value])', ctx)))
  const note = () => JSON.parse(JSON.stringify(vm.runInContext('trendLentNote.value', ctx)))
  assert.deepEqual(legend(), [['總資產', 4200], ['存款', 200], ['投資', 4000]])
  assert.deepEqual(note(), { lentValue: 400 })
  hoveredHistoryDate.value = today
  assert.deepEqual(note(), { lentValue: 400 })
  hoveredHistoryDate.value = yesterday
  assert.equal(note(), null)
  assert.deepEqual(legend(), [['總資產', 4000], ['存款', 100], ['投資', 3900]])
  hoveredHistoryDate.value = null
  latest.value = { id: 14, snapshotDate: yesterday }
  assert.equal(note(), null)
  latest.value = { id: 15, snapshotDate: today }
  trendPayload.value = { history: [{ ...lentRow, lentValue: undefined, totalAssets: 3800, lentWarning: true }] }
  assert.deepEqual(note(), { warning: true })
  trendPayload.value = { history: [{ ...lentRow, lentValue: undefined, totalAssets: 3800 }] }
  assert.equal(note(), null)
  trendPayload.value = { history: [] }
  assert.equal(note(), null)
  trendPayload.value = { history: [{ id: 14, snapshotDate: yesterday, lentValue: 300 }, lentRow] }
  assert.deepEqual(note(), { lentValue: 400 })
  hoveredHistoryDate.value = yesterday
  assert.deepEqual(note(), { lentValue: 300 })
  trendPayload.value = { history: [{ id: 14, snapshotDate: yesterday, lentWarning: true }, lentRow] }
  assert.deepEqual(note(), { warning: true })
})

// 真 SFC、真面板 loader，僅替換時鐘與兩個 GET 邊界。台美英沿用管理頁的合成金額。
async function dashboardSummaryFixture() {
  const snapshot = { id: 15, snapshotDate: '2026-10-29' }
  const liveAssets = { snapshotId: 15, snapshotDate: snapshot.snapshotDate, stocks: [
    { holdingId: 1, market: '台股', stockCode: '00001B', liveValue: 1050 },
    { holdingId: 2, market: '美股', stockCode: 'TEST', liveValue: 1200 },
    { holdingId: 3, market: '美股', stockCode: 'TEST', liveValue: 800 },
    { holdingId: 4, market: '英股', stockCode: 'TEST', liveValue: 300 }
  ] }
  const cashSummary = { basis: 'LIVE', totalAssets: 3850.25, totalStockValue: 3350,
    totalTwStockValue: 1050, totalUsStockValue: 2000, totalUkStockValue: 300 }
  const snapshots = { value: [snapshot] }
  const h = { now: new Date('2026-10-29T15:59:00Z'), snapshots, liveAssets, cashSummary,
    response: { liveAssets, cashSummary }, requests: [] }
  const panelNames = ['kpis', 'allocation']
  const loader = createDashboardPanelLoader({ panelNames, stateFactory: reactive,
    request: (panel, options) => {
      h.requests.push({ panel, options })
      return h.readPanel ? h.readPanel(panel) : { data: { snapshot, liveAssets, cashSummary: { ...cashSummary } } }
    } })
  await loader.select(15, { allocation: { tab: 'category' } })
  h.requests.length = 0
  const panelData = panel => loader.states[panel].data?.data
  const ctx = page('../views/DashboardView.vue', [
    'refreshMarketStatus', 'applyRealtimeSummary', 'summaryRefreshInputs', 'shouldApplyLive', 'kpiCards',
    'eligibleSummaryMarkets', 'summaryInputs', 'trackMixedSummary'
  ], {
    isMounted: true, selectedSnapshotId: { value: 15 }, snapshots, latest: { value: snapshot },
    panels: loader.states, panelLoader: loader, panelData, livePrices: { kpis: {}, allocation: {} },
    livePriceStream: { visible: () => true }, bffApi: { dashboard: { realtime: async () => h.response } },
    dashboardLiveIdentityMatches, isDashboardLivePriceEligible: (...args) => isDashboardLivePriceEligible(...args, h.now),
    isDashboardSnapshotRollover: (...args) => isDashboardSnapshotRollover(...args, h.now),
    computed, watch, kpiPayload: computed(() => panelData('kpis')), filteredHistory: ref([]), formatCurrency: v => v
  }, 'let statusInFlight = false, statusController = null;')
  for (const panel of panelNames) ctx.trackMixedSummary(panel)
  return Object.assign(h, { loader, panelData, refresh: ctx.refreshMarketStatus,
    total: () => vm.runInContext('kpiCards.value[0].value', ctx) })
}

test('realtime 同份完整摘要原子更新，缺值、錯 ID、歷史、換 tab、較早的批次及有效出借都受保護', async () => {
  const h = await dashboardSummaryFixture()
  const cashSummary = { ...h.cashSummary, totalAssets: 3880.25, totalStockValue: 3380, totalUsStockValue: 2030 }
  const liveAssets = { ...h.liveAssets, liveTotalAssets: 3880.25 }
  for (const change of [{ snapshotId: 14 }, { snapshotDate: '2026-10-28' }]) {
    h.response = { cashSummary, liveAssets: { ...liveAssets, ...change } }
    await h.refresh()
    assert.equal(h.total(), 3850.25)
  }
  h.response = { liveAssets, cashSummary: { ...cashSummary, totalUsStockValue: null } }
  await h.refresh()
  assert.equal(h.total(), 3850.25)
  h.response = { liveAssets, cashSummary }
  h.snapshots.value.unshift({ id: 16 })
  await h.refresh()
  assert.equal(h.total(), 3850.25)
  h.snapshots.value.shift()
  await h.refresh()
  assert.equal(h.total(), 3880.25)
  assert.equal(h.panelData('kpis').liveAssets.liveTotalAssets, 3880.25)
  assert.deepEqual(h.panelData('allocation').cashSummary, cashSummary)
  assert.equal(h.requests.length, 0)
  h.panelData('kpis').lentAdjustment = { totalAssets: 4200 }
  h.response = { liveAssets, cashSummary: h.cashSummary }
  await h.refresh()
  assert.equal(h.total(), 4200)

  const stale = deferred()
  h.response = stale.promise
  const pending = h.refresh()
  h.readPanel = panel => panel === 'kpis'
    ? { data: { ...h.panelData(panel), lentAdjustment: null, cashSummary } } : { data: { snapshot: h.snapshots.value[0], usLookthrough: {} } }
  await h.loader.retry('kpis')
  await h.loader.run('allocation', { context: { tab: 'usStock' } })
  stale.resolve({ liveAssets, cashSummary: h.cashSummary })
  await pending
  assert.equal(h.total(), 3880.25)
  assert.equal(h.panelData('allocation').cashSummary, undefined)
})

test('跨午夜只有市場資格或合格行情變動才重讀各面板，失敗與等待期間保留舊值', async () => {
  const h = await dashboardSummaryFixture()
  h.now = new Date('2026-10-29T16:16:00Z') // 台北先跨日，美英仍為 10/29
  h.response = { liveAssets: h.liveAssets }
  const slow = deferred()
  h.readPanel = () => slow.promise
  await h.refresh()
  await h.refresh()
  assert.deepEqual(h.requests.map(r => r.panel), ['kpis', 'allocation'])
  assert.equal(h.requests[1].options.context.tab, 'category')
  assert.equal(h.total(), 3850.25)
  const mixed = { ...h.cashSummary, basis: 'MIXED', totalTwStockValue: 1000, totalStockValue: 3300, totalAssets: 3800 }
  const snapshot = h.panelData('kpis').snapshot
  slow.resolve({ data: { snapshot, liveAssets: h.liveAssets, cashSummary: mixed } })
  await flush()
  assert.equal(h.total(), 3800)
  const stocks = h.liveAssets.stocks.map(row => ({ ...row, updatedAt: '2026-10-29T16:20:00Z' }))
  stocks[0].liveValue = 9999 // 台股不再合格，忽略其變化
  h.response = { liveAssets: { ...h.liveAssets, stocks } }
  await h.refresh()
  await h.refresh()
  assert.equal(h.requests.length, 2)
  stocks[2].liveValue = 830
  h.readPanel = () => { throw Error('timeout') }
  await h.refresh()
  await h.refresh()
  assert.equal(h.requests.length, 4)
  assert.match(h.loader.states.kpis.refreshError.message, /timeout/)
  assert.equal(h.total(), 3800)
  h.now = new Date('2026-10-30T01:00:00Z') // 倫敦跨日，但美股仍為 10/29
  h.readPanel = () => ({ data: { snapshot, liveAssets: h.response.liveAssets,
    cashSummary: { ...mixed, totalAssets: 3830, totalStockValue: 3330, totalUsStockValue: 2030 } } })
  await h.refresh()
  await h.refresh()
  assert.equal(h.requests.length, 6)
  assert.equal(h.total(), 3830)
  h.now = new Date('2026-10-30T06:00:00Z') // 三市場均換日
  h.readPanel = () => ({ data: { snapshot, liveAssets: h.response.liveAssets, cashSummary: { ...mixed, basis: 'CLOSE' } } })
  await h.refresh()
  await h.refresh()
  assert.equal(h.requests.length, 8)
  assert.equal(h.total(), 3800)
})

test('Dashboard refreshes verified lending on the current snapshot without refreshing historical panels', async () => {
  const selectedSnapshotId = { value: 15 }
  const runs = []
  const lentPositions = [{ lentShares: 3000 }]
  const panelNames = ['kpis', 'allocation', 'stock-values', 'holdings']
  const panels = Object.fromEntries(panelNames.map(panel => [panel, { loading: false }]))
  panels.trend = { data: { history: [] }, loading: false, context: {} }
  const ctx = page('../views/DashboardView.vue', ['refreshTrend', 'refreshLentHoldingPanels'], {
    isMounted: true, livePriceStream: { visible: () => true },
    panels, selectedSnapshotId, snapshots: { value: [{ id: 15 }] },
    panelData: () => ({ lentHoldings: { displayPositions: lentPositions } }),
    retryPanel: panel => runs.push(panel),
    panelLoader: { run: panel => runs.push(panel) }
  })

  await ctx.refreshTrend()
  assert.deepEqual(runs.splice(0), [...panelNames, 'trend'])
  selectedSnapshotId.value = 14
  await ctx.refreshTrend()
  assert.deepEqual(runs.splice(0), ['trend'])
  selectedSnapshotId.value = 15
  lentPositions.length = 0
  await ctx.refreshTrend()
  assert.deepEqual(runs, ['trend'])
})

test('Dashboard realtime rollover skips trend after a recent trend refresh', async () => {
  const clock = new Timers(), trendReads = [], selects = []
  const oldSnapshot = { id: 15, snapshotDate: '2026-11-13' }, nextSnapshot = { id: 15, snapshotDate: '2026-11-14' }
  const liveAssets = { snapshotId: 15, snapshotDate: '2026-11-14' }
  const panelNames = ['kpis', 'allocation', 'trend', 'deposits', 'stock-values', 'holdings', 'funds']
  const loader = createDashboardPanelLoader({ panelNames, request(panel, { snapshotId }) {
    if (panel === 'trend') trendReads.push(clock.time)
    return { snapshotId, data: { snapshot: oldSnapshot, liveAssets, marketStatus: {} } }
  } })
  await loader.select(15)
  const panelLoader = {
    states: loader.states,
    update: loader.update,
    run: loader.run,
    cancel: loader.cancel,
    select(id, contexts, options) { selects.push({ id, contexts, options }); return loader.select(id, contexts, options) }
  }
  const snapshots = { value: [oldSnapshot] }
  const ctx = dashboardPage(clock, [
    'valuationRefresh', 'trendRefresh', 'startBackgroundTimers', 'pauseBackgroundReads', 'refreshTrend', 'refreshMarketStatus',
    'refreshLatestSnapshotForRollover'
  ], {
    isMounted: true, livePriceStream: { visible: () => true },
    livePrices: Object.fromEntries(panelNames.filter(panel => panel !== 'trend').map(panel => [panel, {}])),
    panels: loader.states, panelLoader, selectedSnapshotId: { value: 15 }, snapshots, latest: { value: oldSnapshot },
    allocationTab: { value: 'category' }, livePanelRefreshScope: new Map(),
    panelData: panel => loader.states[panel]?.data?.data ?? null,
    bffApi: { dashboard: { realtime: async () => ({ liveAssets }), snapshots: async () => [nextSnapshot] } },
    isDashboardSnapshotRollover: snapshot => snapshot?.id === 15 && snapshot.snapshotDate === '2026-11-13'
      && liveAssets.snapshotId === 15 && liveAssets.snapshotDate === '2026-11-14',
    dashboardLiveIdentityMatches: () => false
  })
  vm.runInContext('trendRefresh.request()', ctx)
  await clock.tick(0)
  const trendGeneration = loader.states.trend.generation, trendData = loader.states.trend.data
  ctx.startBackgroundTimers()
  await clock.tick(5000)
  await flush()
  assert.deepEqual(trendReads, [0, 0], 'only initial and the earlier scheduled trend read ran')
  assert.equal(selects.length, 1)
  assert.deepEqual(JSON.parse(JSON.stringify(selects[0].options)), { excludePanels: ['trend'] })
  assert.equal(loader.states.trend.generation, trendGeneration)
  assert.strictEqual(loader.states.trend.data, trendData)
  assert.equal(clock.time, 5000)
  ctx.pauseBackgroundReads()
  assert.equal(clock.intervalCount(), 0)
})

test('Dashboard realtime restores unavailable live projection once and leaves look-through allocation tab untouched', async () => {
  const snapshot = { id: 15, snapshotDate: '2026-10-30' }
  const live = { snapshotId: 15, snapshotDate: '2026-10-30' }
  const tuple = usLiveQuote('GOOGL', 285.17, '2026-10-30T00:16:00+08:00')
  const panels = {
    kpis: { data: { data: { snapshot, liveAssets: null, stockPrices: [{ ...tuple }] }, warnings: [] }, generation: 2, loading: false, context: {} },
    allocation: { data: { data: { snapshot, classifiedHoldings: [{ name: '科技 ETF' }], twLookthrough: null, usLookthrough: {} }, warnings: [] }, generation: 4, loading: false, context: { tab: 'usStock' } },
    'stock-values': { data: null, generation: 0, loading: false, context: {} },
    holdings: { data: null, generation: 0, loading: false, context: {} },
    trend: { data: null, generation: 0, loading: false, context: {} }
  }
  const livePrices = { kpis: { '美股_GOOGL': { ...tuple, tradingDate: '2026-10-30' } }, allocation: {}, 'stock-values': {}, holdings: {} }
  const refreshes = [], fixedNow = new Date('2026-10-29T16:16:00Z')
  const eligible = (...args) => isDashboardLivePriceEligible(...args, fixedNow)
  const ctx = page('../views/DashboardView.vue', ['refreshMarketStatus', 'refreshPanelForLive'], {
    isMounted: true, statusInFlight: false, selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, latest: { value: snapshot },
    panels, livePrices, livePriceStream: { visible: () => true, overlay: quote => quote },
    bffApi: { dashboard: { realtime: async () => ({ liveAssets: live, stockPrices: [tuple], marketStatus: {} }) } },
    panelLoader: {
      update(panel, generation, transform) {
        if (!panels[panel]?.data || panels[panel].generation !== generation) return false
        panels[panel].data = transform(panels[panel].data); return true
      },
      run(panel, options) { refreshes.push({ panel, options }); return Promise.resolve(null) }
    },
    dashboardLiveIdentityMatches: (...args) => dashboardLiveIdentityMatches(...args),
    isDashboardLivePriceEligible: eligible,
    isDashboardSnapshotRollover: () => false,
    panelData: panel => panels[panel]?.data?.data ?? null,
    refreshLatestSnapshotForRollover: () => assert.fail('same-date projection recovery is not a snapshot rollover'),
    livePanelRefreshScope: new Map(),
    mergeLiveQuote: (current, incoming) => mergeLiveQuote(current, incoming, '2026-10-29'),
    marketToday: market => market === '美股' ? '2026-10-29' : '2026-10-30',
    isAcceptedTodayQuote: (quote, day) => quote.tradingDate === day && ['LIVE', 'VERIFIED_CLOSE'].includes(quote.quoteStatus)
  }, 'let statusController = null;')
  await ctx.refreshMarketStatus()
  assert.deepEqual(refreshes.map(item => item.panel), ['kpis'])
  assert.equal(panels.kpis.data.data.liveAssets, null)
  assert.equal(panels.allocation.data.data.usLookthrough instanceof Object, true)
  assert.deepEqual(panels.allocation.context, { tab: 'usStock' })

  const preserved = []
  panels.allocation.context = { tab: 'usStock' }
  const refreshContext = page('../views/DashboardView.vue', ['refreshPanelForLive'], {
    isMounted: true, selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }, panels,
    livePanelRefreshScope: new Map(), marketToday: () => '2026-10-30',
    panelLoader: { run: (panel, options) => preserved.push({ panel, options }) }
  })
  refreshContext.refreshPanelForLive('allocation', 15, '2026-10-30')
  assert.equal(preserved[0].options.context.tab, 'usStock')
})

test('Dashboard frozen latest close keeps its own changes without using unrelated live comparisons', () => {
  const snapshot = { id: 15, snapshotDate: '2026-10-30' }
  const quote = { market: '美股', stockCode: 'GOOGL', tradingDate: '2026-10-30',
    quoteStatus: 'VERIFIED_CLOSE', price: 285.17, priceChange: -39.72, changePercent: -12.22 }
  const prices = { '美股_GOOGL': quote }
  const selection = { value: 15 }
  const ctx = page('../views/DashboardView.vue', ['getPriceCell'], {
    selectedSnapshotId: selection, snapshots: { value: [snapshot] },
    holdingPayload: { value: { snapshot, liveAssets: null } }, livePrices: { holdings: prices },
    isRowClosePending: () => false, getRealtimePrice: () => null
  })
  const row = { market: '美股', stockCode: 'GOOGL', stockPrice: 285.17 }
  assert.equal(ctx.getPriceCell(row).priceChange, -39.72)
  assert.equal(ctx.getPriceCell(row).changePercent, -12.22)
  quote.quoteStatus = 'PREVIOUS_CLOSE'
  quote.tradingDate = '2026-10-29' // Weekend/holiday can use the preceding actual close.
  assert.equal(ctx.getPriceCell(row).priceChange, -39.72)
  quote.price = 324.81
  assert.equal(ctx.getPriceCell(row).priceChange, null)
  quote.price = 285.17
  quote.tradingDate = '2026-10-31'
  assert.equal(ctx.getPriceCell(row).priceChange, null)
  quote.tradingDate = '2026-10-30'
  quote.quoteStatus = 'LIVE'
  assert.equal(ctx.getPriceCell(row).priceChange, null)
  quote.quoteStatus = 'VERIFIED_CLOSE'
  selection.value = 14
  assert.equal(ctx.getPriceCell(row).priceChange, null)
})

test('Dashboard CLOSE_PENDING remains visible while eligible live-assets are unavailable', () => {
  const snapshot = { id: 15, snapshotDate: marketToday('台股') }
  const quote = { market: '美股', stockCode: 'GOOGL', tradingDate: snapshot.snapshotDate,
    quoteStatus: 'CLOSE_PENDING', price: null }
  const ctx = page('../views/DashboardView.vue', ['isBaselineToday', 'getQuoteForRow', 'isRowClosePending'], {
    selectedSnapshotId: { value: 15 }, snapshots: { value: [snapshot] }
  })
  assert.equal(ctx.isRowClosePending({ market: '美股', stockCode: 'GOOGL' }, { '美股_GOOGL': quote }, snapshot, null), true)
})
test('Radar real handler updates exact stock, detail and TW0000 quote while decision evidence stays frozen', () => {
  const row = { ...older(), score: 90, regime: 'BULL', action: 'WAIT', reasons: ['frozen'], indicators: { k: 10 } }
  const market = { ...older(), stockCode: '0000', score: 80, regime: 'BULL', asOfDate: yesterday, liveUpdatedAt: `${today}T10:00:01` }
  const usMarket = { price: 1, asOfDate: yesterday, score: 60 }
  const detail = { ...row }
  const ctx = page('../views/TradingRadarView.vue', ['applyPriceUpdate', 'detailKey'], { radar: { value: { stocks: [row], market, usMarket } }, detailStates: { '台股\u00002330': { tuple: { stock: detail } } } })
  ctx.applyPriceUpdate(quote()); assert.equal(row.price, 110); assert.equal(detail.price, 110)
  ctx.applyPriceUpdate(quote({ stockCode: '0000', price: 20000 })); assert.equal(market.price, 20000)
  ctx.applyPriceUpdate(quote({ market: '美股', stockCode: 'VT', price: 5 })); assert.equal(usMarket.price, 1)
  ctx.applyPriceUpdate(older()); assert.equal(row.price, 110)
  assert.equal(row.score, 90); assert.equal(row.action, 'WAIT'); assert.equal(row.indicators.k, 10); assert.equal(market.score, 80); assert.equal(market.asOfDate, yesterday)
})
test('WatchStock real handler only patches quotes, keeps alert/technical snapshots and index comparison intact', () => {
  const row = { ...older(), lastTriggeredPrice: 88, kValue: 20, conditions: [{ triggered: false }], monthlyMa: 90 }
  const index = { ...older(), stockCode: '0000', previousClose: 19999 }
  const ctx = page('../views/WatchStockView.vue', ['applyLivePrice'], { list: { value: [row, index] } })
  ctx.applyLivePrice(quote({ openPrice: 100, highPrice: 115, volume: null, lastTriggeredPrice: 999, monthlyMa: 999 }))
  assert.equal(row.price, 110); assert.equal(row.highPrice, 115); assert.equal(row.volume, null); assert.equal(row.monthlyMa, 90); assert.equal(row.lastTriggeredPrice, 88); assert.equal(row.conditions[0].triggered, false)
  ctx.applyLivePrice(quote({ stockCode: '0000', previousClose: 1 })); assert.equal(index.previousClose, 19999)
})
test('SnapshotForm actual handlers preserve dirty/manual fields, gate scope/date and reject late enriched HTTP', () => {
  const f = fixture(); const stop = f.stream.subscribe({})
  const row = { ...older(), latestPrice: 100, shares: 50, investmentCost: 1000, dividendRate: 0.04, stockName: '台積電', brokerRows: [{ shares: 10 }] }
  const form = reactive({ snapshotDate: today, stocks: [row] }), loadedFormKey = { value: 'new' }, formBlocked = { value: false }, readScope = { disposed: false }
  const ctx = page('../views/SnapshotFormView.vue', ['applyLivePrice', 'applyEnrichedPrices', 'withoutDirtyChange'], { form, loadedFormKey, routeKey: () => 'new', formBlocked, readScope, livePriceStream: f.stream, watch }, 'let programmaticChange = false; let userEdited = false;')
  vm.runInContext("watch(() => form.stocks, () => { if (!programmaticChange) userEdited = true }, { deep: true, flush: 'sync' })", ctx)
  ctx.applyLivePrice(quote()); assert.equal(row.latestPrice, 110); assert.equal(vm.runInContext('userEdited', ctx), false); assert.equal(vm.runInContext('programmaticChange', ctx), false)
  ctx.applyEnrichedPrices([older()], [row], false); assert.equal(row.latestPrice, 110)
  form.snapshotDate = yesterday; ctx.applyLivePrice(quote({ price: 120 })); assert.equal(row.latestPrice, 110)
  form.snapshotDate = today; loadedFormKey.value = 'other'; ctx.applyLivePrice(quote({ price: 120 })); assert.equal(row.latestPrice, 110)
  loadedFormKey.value = 'new'; formBlocked.value = true; ctx.applyLivePrice(quote({ price: 120 })); assert.equal(row.latestPrice, 110)
  assert.equal(row.shares, 50); assert.equal(row.investmentCost, 1000); assert.equal(row.dividendRate, 0.04); assert.equal(row.brokerRows[0].shares, 10); stop()
})

function dialogFixture(clock, api, stream = null) {
  const props = { modelValue: true, stock: { market: '台股', stockCode: '2330' } }
  const state = { props, activeTab: { value: 'chart' }, isIntraday: { value: true }, intradayLoading: { value: false }, intradaySession: { value: null }, intradayTicks: { value: [] }, quoteRequestToken: { value: 0 }, quoteDetailLoading: { value: false }, quoteDetail: { value: null }, latestTrade: { value: null }, livePriceStream: stream ?? { visible: () => clock.visible, quotes: () => [], subscribe: () => () => {} }, bffApi: { stockAnalysis: api }, createTrailingRefresh: (read, options) => createTrailingRefresh(read, { ...options, ...clock.options }) }
  const ctx = page('../components/StockAnalysisDialog.vue', ['liveIdentity', 'liveCurrent', 'applyLatestTrade', 'replayLatestTrade', 'fetchIntraday', 'fetchQuoteDetail', 'requestLiveRead', 'quoteDetailRefreshEligible', 'stopBookRefreshTimer', 'syncBookRefreshTimer', 'pauseLiveReads', 'syncLiveSubscription', 'intradayRefresh', 'bookRefresh', 'bookRefreshTimer'], { ...state, setInterval: clock.options.setInterval, clearInterval: clock.options.clearInterval },
    'let liveGeneration = 0, intradayRequest = null, bookRequest = null, intradayController = null, bookController = null, stopLivePrices = null;')
  return { ctx, ...state }
}
const session = price => ({ tradingDate: today, ticks: [{ price, time: '10:00:02', volume: 1 }], lastPrice: price })
test('Dialog actual session handler delays >=300ms, tails final tick, uses canonical readOnly GET and no overlap', async () => {
  const clock = new Timers(), calls = []
  const d = dialogFixture(clock, { getIntradayTicks: async (...args) => { calls.push({ at: clock.time, args }); return session(calls.length === 1 ? 100 : 110) } })
  d.ctx.requestLiveRead(); await clock.tick(299); assert.equal(calls.length, 0)
  await clock.tick(1); assert.equal(calls.length, 1); assert.equal(calls[0].args[3].readOnly, true)
  assert.equal(d.intradaySession.value.comparisonPrice, null) // incomplete comparison tuple stays unavailable, never derived
  assert.equal(d.intradayTicks.value[0].price, 100)
  await clock.tick(1000); assert.equal(calls.length, 2); assert.equal(d.intradayTicks.value[0].price, 110)
  await clock.tick(5000); assert.equal(calls.length, 2)
  d.isIntraday.value = false; d.ctx.requestLiveRead(); await clock.tick(5000); assert.equal(calls.length, 2)
})
test('Dialog actual generation/abort fences switch stock and close; initial read keeps reference default', async () => {
  const clock = new Timers(), gate = deferred(), calls = []
  const d = dialogFixture(clock, { getIntradayTicks: (...args) => { calls.push(args); return gate.promise } })
  const request = d.ctx.fetchIntraday(); await flush(); assert.equal(calls[0][3].readOnly, false)
  d.ctx.pauseLiveReads(); assert.equal(calls[0][3].signal.aborted, true)
  d.props.stock = { stockCode: '2317', market: '台股' }
  gate.resolve(session(999)); await request; assert.equal(d.intradaySession.value, null)
  d.props.modelValue = false; await d.ctx.fetchIntraday(true); assert.equal(calls.length, 1)
})
test('Dialog book real handler only reads open book tab, minimum two seconds and no price synthesis', async () => {
  const clock = new Timers(), calls = []
  const d = dialogFixture(clock, { getIntradayTicks: async () => session(100), getQuoteDetail: async () => { calls.push(clock.time); return { available: true, canonicalRevision: calls.length, levels: [{ bidPrice: 1 }] } } })
  d.isIntraday.value = false; d.ctx.requestLiveRead(); await clock.tick(3000); assert.equal(calls.length, 0)
  d.activeTab.value = 'quote-detail'; d.ctx.requestLiveRead(); await clock.tick(300); assert.equal(calls.length, 1)
  for (let i = 0; i < 20; i++) { d.ctx.requestLiveRead(); await clock.tick(100) }
  await clock.tick(5000); for (let i = 1; i < calls.length; i++) assert.ok(calls[i] - calls[i - 1] >= 2000)
  assert.equal(d.quoteDetail.value.levels[0].bidPrice, 1)
  d.activeTab.value = 'chart'; const before = calls.length; d.ctx.requestLiveRead(); await clock.tick(5000); assert.equal(calls.length, before)
})
test('Dialog quote-detail interval refreshes without SSE and repeated starts keep one timer', async () => {
  const clock = new Timers(), calls = []
  const d = dialogFixture(clock, { getQuoteDetail: async () => {
    calls.push(clock.time)
    return { available: true, canonicalRevision: calls.length, sourceTime: `t${calls.length}`, levels: [{ level: 1, bidVolumeLots: calls.length }] }
  } })
  d.activeTab.value = 'quote-detail'
  d.ctx.syncBookRefreshTimer(); const firstTimer = d.ctx.bookRefreshTimer
  d.ctx.syncBookRefreshTimer()
  assert.equal(clock.intervalCount(), 1); assert.equal(d.ctx.bookRefreshTimer, firstTimer)
  await clock.tick(6400)
  assert.equal(calls.length, 3)
  assert.ok(calls.every((at, i) => i === 0 || at - calls[i - 1] >= 2000))
  assert.equal(d.quoteDetail.value.canonicalRevision, 3); assert.equal(d.quoteDetail.value.sourceTime, 't3')
  d.ctx.stopBookRefreshTimer(); d.ctx.stopBookRefreshTimer(); assert.equal(clock.intervalCount(), 0)
})
test('Dialog quote-detail timer shares bookRefresh throttle with catchup and coalesces requests during slow reads', async () => {
  const clock = new Timers(), gate = deferred(), calls = []
  const d = dialogFixture(clock, { getQuoteDetail: (...args) => {
    calls.push(clock.time)
    return calls.length === 1 ? gate.promise : Promise.resolve({ available: true, canonicalRevision: calls.length, levels: [] })
  } })
  d.activeTab.value = 'quote-detail'; d.ctx.syncBookRefreshTimer(); d.ctx.requestLiveRead()
  await clock.tick(300); assert.equal(calls.length, 1)
  await clock.tick(6000); d.ctx.requestLiveRead() // Same path used by SSE/catchup while the first GET is pending.
  assert.equal(calls.length, 1, 'timer pulses and catchup cannot overlap the pending read')
  gate.resolve({ available: true, canonicalRevision: 1, levels: [] })
  await flush(); await clock.tick(300); assert.equal(calls.length, 2)
  await clock.tick(2000); assert.equal(calls.length, 3)
  assert.ok(calls.every((at, i) => i === 0 || at - calls[i - 1] >= 2000))
  assert.equal(d.quoteDetail.value.canonicalRevision, 3)
  d.ctx.stopBookRefreshTimer()
})
test('Dialog quote-detail timer stops and resumes across hidden, tab, stock, close and pause cleanup states', () => {
  const clock = new Timers(), d = dialogFixture(clock, { getQuoteDetail: async () => ({ available: true }) })
  d.activeTab.value = 'quote-detail'; d.ctx.syncBookRefreshTimer()
  assert.equal(clock.intervalCount(), 1)
  clock.visible = false; d.ctx.pauseLiveReads(); d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 0)
  clock.visible = true; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 1)
  d.activeTab.value = 'chart'; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 0)
  d.activeTab.value = 'quote-detail'; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 1)
  for (const stock of [
    { market: '美股', stockCode: 'AAPL' },
    { market: '台股', stockCode: '' },
    { market: '台股', stockCode: '0000' }
  ]) {
    d.ctx.pauseLiveReads(); d.props.stock = stock; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 0)
  }
  d.props.stock = { market: '台股', stockCode: '2317' }; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 1)
  d.ctx.pauseLiveReads(); d.props.modelValue = false; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 0)
  d.props.modelValue = true; d.ctx.syncBookRefreshTimer(); assert.equal(clock.intervalCount(), 1)
  d.ctx.pauseLiveReads() // onUnmounted uses this shared cleanup path.
  assert.equal(clock.intervalCount(), 0)
})
test('quote detail compiled template keeps refresh feedback behind the available-snapshot boundary', () => {
  const file = new URL('../components/StockAnalysisDialog.vue', import.meta.url)
  const dialog = readFileSync(file, 'utf8')
  const { descriptor } = parse(dialog)
  const fragment = descriptor.template.content.match(/<el-tab-pane(?=[^>]*\bname="quote-detail")[\s\S]*?<\/el-tab-pane>/)?.[0]
  assert.ok(fragment, 'real quote-detail tab template exists')
  const { code, errors } = compileTemplate({ source: fragment, filename: file.pathname, id: 'quote-detail-refresh-contract', compilerOptions: { mode: 'function' } })
  assert.deepEqual(errors, [])
  assert.equal(code.split('_ctx.quoteDetailLoading && !_ctx.quoteDetail?.available').length - 1, 2,
    'button spinner and loading branch both require no available snapshot')
  assert.ok(fragment.indexOf('class="latest-trade"') < fragment.indexOf('class="quote-detail-head"'), 'latest SSE display remains before the independently loaded book snapshot')
  assert.match(dialog, /\['快照成交',fmtQuote\(q\.price\)/, 'canonical quote summary keeps its snapshot meaning explicit')
})
test('Dialog quote detail real handler deduplicates canonical reads and ignores late failures after stock switch or close', async () => {
  const gate = deferred(), calls = []
  const d = dialogFixture(new Timers(), { getQuoteDetail: (...args) => { calls.push(args); return gate.promise } })
  const next = { available: true, canonicalRevision: 2, source: 'FUBON_BOOKS', levels: Array.from({ length: 5 }, (_, i) => ({ level: i + 1, bidPrice: 90 - i, bidVolumeLots: i + 1 })) }
  d.quoteDetail.value = { available: true, canonicalRevision: 1, source: 'YAHOO_TW', levels: [{ level: 1, bidPrice: 80 }] }
  const first = d.ctx.fetchQuoteDetail(), duplicate = d.ctx.fetchQuoteDetail()
  assert.equal(d.quoteDetailLoading.value, true)
  await flush()
  assert.equal(calls.length, 1, 'one in-flight five-level request is shared')
  assert.equal(calls[0][0], '2330'); assert.equal(calls[0][1], '台股'); assert.ok(calls[0][2].signal instanceof AbortSignal)
  gate.resolve(next); await Promise.all([first, duplicate])
  assert.strictEqual(d.quoteDetail.value, next, 'the complete canonical snapshot replaces the prior snapshot')
  assert.equal(d.quoteDetail.value.levels.length, 5); assert.equal(d.quoteDetailLoading.value, false)

  for (const abandon of [
    dialog => { dialog.props.stock = { market: '台股', stockCode: '2317' } },
    dialog => { dialog.props.modelValue = false }
  ]) {
    const late = deferred(), stale = dialogFixture(new Timers(), { getQuoteDetail: () => late.promise })
    const request = stale.ctx.fetchQuoteDetail(); await flush()
    stale.ctx.pauseLiveReads(); stale.quoteDetail.value = null; abandon(stale)
    late.reject(new Error('late request failure')); await request
    assert.equal(stale.quoteDetail.value, null, 'late rejection cannot restore an unavailable result')
    assert.equal(stale.quoteDetailLoading.value, false)
  }
})

test('Dialog real SSE handler replays cache and applies only ordered current-stock tuples independently of late book snapshots', async () => {
  const clock = new Timers(), streamFixture = fixture({ clock }), book = deferred()
  const releaseFeeder = streamFixture.stream.subscribe({})
  streamFixture.sources[0].open()
  streamFixture.sources[0].emit(quote({ source: 'FUBON_WS_AGGREGATES', updatedAt: `${today}T10:00:02.345176000` }))
  const snapshot = { available: true, source: 'YAHOO_TW', sourceTime: `${today}T10:00:02`, price: 100, levels: [{ level: 1, bidPrice: 99 }] }
  const d = dialogFixture(clock, { getQuoteDetail: () => book.promise }, streamFixture.stream)
  d.isIntraday.value = false
  d.ctx.syncLiveSubscription() // Existing open stream invokes catchup; cache replay does not need a book GET.
  assert.equal(d.latestTrade.value.price, 110)
  assert.equal(d.latestTrade.value.source, 'FUBON_WS_AGGREGATES')
  assert.equal(d.latestTrade.value.updatedAt, `${today}T10:00:02.345176000`)

  streamFixture.sources[0].emit(quote({ updatedAt: `${today}T10:00:03.765034000` }))
  await clock.tick(500)
  assert.equal(d.latestTrade.value.price, 110, 'same-price event advances its source time without a fabricated price change')
  assert.equal(d.latestTrade.value.updatedAt, `${today}T10:00:03.765034000`)
  streamFixture.sources[0].emit(quote({ price: 120, priceChange: 20, changePercent: 20, updatedAt: `${today}T10:00:04` }))
  await clock.tick(500)
  assert.equal(d.latestTrade.value.price, 120)

  const current = d.latestTrade.value
  d.ctx.applyLatestTrade(quote({ price: 115, updatedAt: `${today}T10:00:03` }))
  d.ctx.applyLatestTrade(quote({ stockCode: '2317', price: 130, updatedAt: `${today}T10:00:05` }))
  d.ctx.applyLatestTrade(quote({ tradingDate: yesterday, price: 130, updatedAt: `${yesterday}T10:00:05` }))
  assert.strictEqual(d.latestTrade.value, current, 'out-of-order, wrong-stock and prior-day LIVE tuples are ignored')

  const pendingBook = d.ctx.fetchQuoteDetail(); await flush()
  assert.equal(d.quoteDetailLoading.value, true)
  d.ctx.applyLatestTrade(quote({ price: 121, priceChange: 21, changePercent: 21, updatedAt: `${today}T10:00:05` }))
  book.resolve(snapshot); await pendingBook
  assert.strictEqual(d.quoteDetail.value, snapshot, 'book remains a complete canonical snapshot')
  assert.equal(d.latestTrade.value.price, 121, 'late book completion cannot overwrite the independent SSE tuple')

  streamFixture.sources[0].emit(quote({ price: 121, priceChange: null, changePercent: null, updatedAt: `${today}T10:00:06` }))
  await clock.tick(500)
  assert.equal(d.latestTrade.value.priceChange, null); assert.equal(d.latestTrade.value.changePercent, null, 'explicit null comparison values remain null')
  streamFixture.sources[0].emit(quote({ quoteStatus: 'CLOSE_PENDING', price: 121, priceChange: null, changePercent: null, updatedAt: `${today}T10:00:07` }))
  await clock.tick(500)
  const closed = d.latestTrade.value
  d.ctx.applyLatestTrade(quote({ price: 130, updatedAt: `${today}T10:00:08` }))
  assert.strictEqual(d.latestTrade.value, closed, 'close-pending fence blocks later LIVE events')

  d.ctx.pauseLiveReads(); assert.equal(d.latestTrade.value, null, 'pause clears latest-trade state')
  d.ctx.replayLatestTrade(); assert.equal(d.latestTrade.value.quoteStatus, 'CLOSE_PENDING', 'visible catchup can restore a legal cached close state')
  d.props.stock = { market: '台股', stockCode: '2317' }; d.ctx.syncLiveSubscription()
  assert.equal(d.latestTrade.value, null, 'stock switch clears the prior symbol and cannot replay its cache')
  d.props.modelValue = false; d.ctx.syncLiveSubscription()
  assert.equal(d.latestTrade.value, null, 'close clears latest-trade state')
  d.ctx.pauseLiveReads(); releaseFeeder()
})

test('Dialog latest-trade presentation never labels a prior close as live and preserves true close status', () => {
  const latestTrade = ref(null)
  const ctx = page('../components/StockAnalysisDialog.vue', [
    'fmtQuote', 'signed', 'latestTradeIsToday', 'latestTradeCanDisplay', 'latestTradeStatusText',
    'latestTradePrice', 'latestTradeChange', 'latestTradeChangePercent', 'latestTradeSourceLabel', 'latestTradeTime'
  ], { latestTrade, computed })
  const value = name => vm.runInContext(`${name}.value`, ctx)
  assert.equal(value('latestTradeStatusText'), '等待當日即時成交')
  assert.equal(value('latestTradePrice'), '—')

  latestTrade.value = quote({ source: 'FUBON_WS_AGGREGATES', updatedAt: `${today}T10:00:02.345176000` })
  assert.equal(value('latestTradeStatusText'), '即時推播')
  assert.equal(value('latestTradePrice'), '110.00')
  assert.match(value('latestTradeTime'), /\.345$/, 'timezone-less source time is shown in Taipei with millisecond precision')
  assert.equal(value('latestTradeSourceLabel'), '富邦即時彙總')

  latestTrade.value = quote({ quoteStatus: 'PREVIOUS_CLOSE', tradingDate: yesterday, price: 100, updatedAt: `${yesterday}T10:00:02` })
  assert.match(value('latestTradeStatusText'), /前一交易日收盤參考.*等待當日即時成交/)
  assert.equal(value('latestTradePrice'), '—', 'prior-day price cannot appear as the current latest trade')

  latestTrade.value = quote({ quoteStatus: 'CLOSE_PENDING', price: null, priceChange: null, changePercent: null, updatedAt: `${today}T13:30:01` })
  assert.equal(value('latestTradeStatusText'), '收盤確認中')
  assert.equal(value('latestTradePrice'), '—', 'close pending does not retain the earlier live price')
  latestTrade.value = quote({ quoteStatus: 'CLOSE_PENDING', price: 108, priceChange: -2, changePercent: -1.82, updatedAt: `${today}T13:30:01` })
  assert.equal(value('latestTradePrice'), '—', 'a close-pending payload cannot expose an unconfirmed non-null price')
  assert.equal(value('latestTradeChange'), '—')
  assert.equal(value('latestTradeChangePercent'), '—')
  latestTrade.value = quote({ quoteStatus: 'VERIFIED_CLOSE', price: 108, priceChange: -2, changePercent: -1.82, updatedAt: `${today}T13:30:02` })
  assert.equal(value('latestTradeStatusText'), '已驗證收盤')
  assert.equal(value('latestTradePrice'), '108.00', 'verified close is identified by its true status')
})


test('nanosecond source ordering and offset normalization retain exact newest quote', () => {
  const current = quote({ updatedAt: `${today}T10:00:02.123456000` })
  assert.equal(mergeLiveQuote(current, quote({ updatedAt: `${today}T10:00:02.123455000`, price: 1 })), current)
  assert.equal(mergeLiveQuote(current, quote({ updatedAt: `${today}T02:00:02.123455000Z`, price: 1 })), current)
  assert.equal(mergeLiveQuote(current, quote({ updatedAt: `${today}T10:00:02.123457000`, price: 120 })).price, 120)
})
test('queued events from disposed/hidden transport cannot enter a new connection', async () => {
  const f = fixture(); let delivered = 0, caught = 0
  const stop = f.stream.subscribe({ onQuote: () => delivered++, onCatchup: () => caught++ })
  f.sources[0].open(); f.hide(true); f.hide(false)
  const before = caught
  f.sources[0].emit(quote()); f.sources[0].open()
  assert.equal(delivered, 0); assert.equal(caught, before)
  f.sources[1].emit(quote()); await f.clock.tick(500); assert.equal(delivered, 1); stop()
})
test('Radar real HTTP pending and verified close preserve unknown comparison without zero', () => {
  const row = { ...older() }
  const ctx = page('../views/TradingRadarView.vue', ['applyPriceUpdate', 'detailKey'], { radar: { value: { stocks: [row] } }, detailStates: {} })
  ctx.applyPriceUpdate(quote({ quoteStatus: 'CLOSE_PENDING', price: null, changePercent: null }))
  assert.equal(row.quoteStatus, 'CLOSE_PENDING'); assert.equal(row.price, null); assert.equal(row.changePercent, null)
  ctx.applyPriceUpdate(quote({ quoteStatus: 'VERIFIED_CLOSE', price: 115, changePercent: null, updatedAt: `${today}T14:30:00` }))
  assert.equal(row.price, 115); assert.equal(row.changePercent, null)
  ctx.applyPriceUpdate(quote({ price: 999, updatedAt: `${today}T14:31:00` })); assert.equal(row.price, 115)
})
test('actual WatchStock catchup is fenced across hidden-visible generation and disposal', async () => {
  const clock = new Timers(), gate = deferred(), row = older()
  const ctx = page('../views/WatchStockView.vue', ['applyLivePrice', 'catchupPrices'], {
    list: { value: [row] }, livePriceStream: { visible: () => true, overlay: q => q },
    bffApi: { watchStock: { realtime: () => gate.promise } },
    createTrailingRefresh: (read, options) => createTrailingRefresh(read, { ...options, ...clock.options })
  }, 'let liveEpoch = 0, watchDisposed = false;')
  vm.runInContext('catchupPrices.request()', ctx); await clock.tick(0)
  vm.runInContext('liveEpoch++; catchupPrices.cancel()', ctx)
  gate.resolve([quote()]); await flush(); assert.equal(row.price, 100)
})
test('Dialog actual in-flight event reads remain singular and abort on hidden/switch', async () => {
  const clock = new Timers(), gate = deferred(), calls = []
  const d = dialogFixture(clock, { getIntradayTicks: (...args) => { calls.push(args); return gate.promise } })
  d.ctx.requestLiveRead(); await clock.tick(300)
  for (let i = 0; i < 20; i++) { d.ctx.requestLiveRead(); await clock.tick(100) }
  assert.equal(calls.length, 1)
  d.ctx.pauseLiveReads(); assert.equal(calls[0][3].signal.aborted, true)
  d.props.modelValue = false; gate.resolve(session(999)); await flush()
  assert.equal(d.intradaySession.value, null); assert.equal(clock.tasks.size, 0)
})


test('explicit null LIVE comparisons update authoritative price and atomically clear the comparison pair', () => {
  for (const fields of [ { changePercent: null, priceChange: 10 }, { changePercent: 10, priceChange: null },
    { changePercent: null, changePct: 999, priceChange: null } ]) {
    const next = mergeLiveQuote(older(), quote({ price: 120, ...fields }))
    assert.equal(next.price, 120); assert.equal(next.priceChange, null); assert.equal(next.changePercent, null)
  }
  const legacy = quote({ price: 120, changePct: null, priceChange: 10 }); delete legacy.changePercent
  assert.equal(mergeLiveQuote(older(), legacy).changePercent, null)
  for (const field of ['changePercent', 'priceChange']) {
    const missing = quote(); delete missing[field]
    const current = older(); assert.equal(mergeLiveQuote(current, missing), current)
    for (const bad of [undefined, 'NaN', NaN, Infinity, '']) {
      assert.equal(mergeLiveQuote(current, quote({ [field]: bad })), current)
    }
  }
})
test('all real page handlers accept explicit null comparisons, reject missing/NaN, and preserve strategy/manual evidence', () => {
  const f = fixture(); const stop = f.stream.subscribe({})
  const dashboardPrices = { holdings: { '台股_2330': older() }, kpis: { '台股_2330': older() } }
  const dashboardSnapshot = { id: 15, snapshotDate: today }
  const dashboardLiveAssets = { snapshotId: 15, snapshotDate: today }
  const dashboardPanels = { holdings: { snapshot: dashboardSnapshot, liveAssets: dashboardLiveAssets }, kpis: { snapshot: dashboardSnapshot, liveAssets: dashboardLiveAssets } }
  const dashboard = page('../views/DashboardView.vue', ['applyLivePrice'], {
    livePrices: dashboardPrices, valuationRefresh: { request() {} },
    selectedSnapshotId: { value: 15 }, snapshots: { value: [dashboardSnapshot] },
    panelData: panel => dashboardPanels[panel], isDashboardLivePriceEligible,
    refreshPanelForLive: () => assert.fail('fresh same-day tuple should merge directly')
  })
  const watchRow = { ...older(), monthlyMa: 90, lastTriggeredPrice: 80 }
  const watchPage = page('../views/WatchStockView.vue', ['applyLivePrice'], { list: { value: [watchRow] } })
  const radarRow = { ...older(), score: 99, action: 'WAIT' }
  const radarPage = page('../views/TradingRadarView.vue', ['applyPriceUpdate', 'detailKey'], { radar: { value: { stocks: [radarRow] } }, detailStates: {} })
  const formRow = { ...older(), latestPrice: 100, investmentCost: 1234 }
  const form = { snapshotDate: today, stocks: [formRow] }
  const formPage = page('../views/SnapshotFormView.vue', ['applyLivePrice', 'withoutDirtyChange'], {
    form, loadedFormKey: { value: 'new' }, routeKey: () => 'new', formBlocked: { value: false }, readScope: { disposed: false }
  }, 'let programmaticChange = false;')
  const handlers = [q => dashboard.applyLivePrice(q), q => watchPage.applyLivePrice(q), q => radarPage.applyPriceUpdate(q), q => formPage.applyLivePrice(q)]
  const live = quote({ price: 120, changePercent: null, priceChange: 10 })
  handlers.forEach(handler => handler(live))
  for (const row of [dashboardPrices.holdings['台股_2330'], dashboardPrices.kpis['台股_2330'], watchRow, radarRow]) {
    assert.equal(row.price, 120); assert.equal(row.changePercent, null); assert.equal(row.priceChange, null)
  }
  assert.equal(formRow.latestPrice, 120); assert.equal(formRow.priceChangePct, null); assert.equal(formRow.priceChange, null)
  const missing = quote({ price: 999, updatedAt: `${today}T10:00:04` }); delete missing.priceChange
  const missingPct = { ...missing, priceChange: 1 }; delete missingPct.changePercent
  for (const bad of [missing, missingPct, quote({ price: 999, priceChange: 'NaN', updatedAt: `${today}T10:00:04` }), quote({ price: 999, changePercent: 'NaN', updatedAt: `${today}T10:00:04` })]) handlers.forEach(handler => handler(bad))
  assert.equal(watchRow.price, 120); assert.equal(radarRow.price, 120); assert.equal(formRow.latestPrice, 120); assert.equal(dashboardPrices.holdings['台股_2330'].price, 120)
  assert.equal(watchRow.monthlyMa, 90); assert.equal(watchRow.lastTriggeredPrice, 80); assert.equal(radarRow.score, 99); assert.equal(radarRow.action, 'WAIT'); assert.equal(formRow.investmentCost, 1234)
  stop()
})
