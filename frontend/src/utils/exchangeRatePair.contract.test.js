import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const view = readFileSync(new URL('../views/ExchangeRateView.vue', import.meta.url), 'utf8')
const api = readFileSync(new URL('../api/index.js', import.meta.url), 'utf8')
const app = readFileSync(new URL('../App.vue', import.meta.url), 'utf8')
const router = readFileSync(new URL('../router/index.js', import.meta.url), 'utf8')

test('exchange-rate view exposes a labelled, swappable pair with server-selected periods', () => {
  for (const token of [
    '基準幣',
    '報價幣',
    'aria-label="互換基準幣與報價幣"',
    '@click="swapCurrencies"',
    'selectedMonths === option.months',
    'v-for="option in rangeOptions"',
    '1 {{ baseCurrency }}',
    '{{ quoteCurrency }}',
    "watch([baseCurrency, quoteCurrency, selectedMonths]"
  ]) assert.ok(view.includes(token), `missing ${token}`)
  assert.ok(app.includes("title: '匯率查詢'"))
  assert.ok(router.includes("meta: { title: '匯率查詢'"))
})

test('pair requests use the dedicated BFF contract and carry both currencies and months', () => {
  assert.match(api, /getPair: \(base, quote, months, \{ signal \} = \{\}\)/)
  assert.ok(api.includes("'/bff/exchange-rate/pair'"))
  assert.ok(api.includes('params: { base, quote, months }'))
  assert.match(api, /backfillPair: \(base, quote\)/)
  assert.ok(api.includes("'/bff/exchange-rate/pair/backfill'"))
  assert.ok(api.includes('params: { base, quote }'))
  assert.ok(api.includes("'/bff/exchange-rate/pair/export'"))
  assert.ok(api.includes('params: { base, quote, start, end }'))
})

test('query states clear prior results and guard late responses without client-side rate statistics', () => {
  assert.ok(view.includes('rateData.value = []'))
  assert.ok(view.includes('pairResult.value = null'))
  assert.ok(view.includes('requestGeneration.isCurrent(generation)'))
  assert.ok(view.includes('queryController?.abort()'))
  for (const state of ["queryStatus === 'loading'", "queryStatus === 'error'", "queryStatus === 'empty'"]) {
    assert.ok(view.includes(state), `missing state ${state}`)
  }
  assert.equal(view.includes('filteredData'), false)
  assert.equal(view.includes("type: 'average'"), false)
  assert.equal(view.includes('Math.max(...rates)'), false)
  assert.equal(view.includes('rates.reduce('), false)
})

test('manual pair export remains separate from fixed USD/TWD schedules', () => {
  assert.ok(view.includes('const requestBase = baseCurrency.value'))
  assert.ok(view.includes('const requestQuote = quoteCurrency.value'))
  assert.ok(view.includes('exportPair(start, end, requestBase, requestQuote)'))
  assert.ok(view.includes('`${requestBase}_${requestQuote}_'))
  assert.ok(view.includes('固定 USD/TWD 自動匯出排程'))
  assert.ok(view.includes('排程匯出固定為 USD/TWD'))
  assert.ok(view.includes('台幣兌美元_{使用者ID}[_{名稱}]_YYYYMMDD.xlsx'))
  assert.ok(view.includes('立即匯出'))
})
