import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { taipeiDateParts } from './tradingCalendarYearWindow.js'
import { createInvestmentReportLoader } from './investmentReports.js'

function deferred() {
  let resolve
  let reject
  const promise = new Promise((finish, fail) => { resolve = finish; reject = fail })
  return { promise, resolve, reject }
}

const listingWith = (...reports) => ({
  sessions: [
    { code: 'TW_MORNING', reports },
    { code: 'TW_NOON', reports: [] },
    { code: 'US', reports: [] }
  ],
  appendices: []
})

test('預設使用台北日期並保留後端提供的時段和附錄關聯', async () => {
  assert.equal(taipeiDateParts(new Date('2026-12-31T16:00:00Z')).date, '2027-01-01')
  const original = { id: 3, kind: 'DAILY' }
  const listing = listingWith({ id: 4, kind: 'DAILY' }, original)
  listing.appendices = [
    { report: { id: 6, kind: 'LEGACY_APPENDIX' }, original },
    { report: { id: 5, kind: 'LEGACY_APPENDIX' }, original: null }
  ]
  const state = {}
  const loader = createInvestmentReportLoader({ list: async () => listing }, state)
  await loader.list('2027-01-01')
  assert.strictEqual(state.listing, listing)
  assert.deepEqual(state.listing.sessions.map(entry => [entry.code, entry.reports.map(report => report.id)]), [
    ['TW_MORNING', [4, 3]], ['TW_NOON', []], ['US', []]
  ])
  assert.strictEqual(state.listing.appendices[0].original, original)
  assert.equal(state.listing.appendices[1].original, null)
})

test('換日期或正文時取消舊請求，並拒絕延遲回覆', async () => {
  const listings = []
  const details = []
  const state = {}
  const capture = target => (input, { signal }) => {
    const request = deferred()
    target.push({ input, signal, ...request })
    return request.promise
  }
  const loader = createInvestmentReportLoader({ list: capture(listings), detail: capture(details) }, state)
  const olderDate = loader.list('2026-12-10')
  const newerDate = loader.list('2026-12-12')
  assert.equal(listings[0].signal.aborted, true)
  listings[1].resolve(listingWith({ id: 21 }, { id: 22 }))
  await newerDate
  listings[0].resolve(listingWith({ id: 20 }))
  await olderDate
  assert.deepEqual(state.listing.sessions[0].reports.map(r => r.id), [21, 22])

  const first = loader.open(21)
  const second = loader.open(22)
  assert.equal(details[0].signal.aborted, true)
  details[1].resolve({ id: 22, text: '目前所選報告' })
  await second
  details[0].resolve({ id: 21, text: '過期回覆' })
  await first
  assert.equal(state.detail.text, '目前所選報告')

  const opening = loader.open(21)
  const changingDate = loader.list('2026-12-11')
  assert.equal(details[2].signal.aborted, true)
  details[2].resolve({ id: 21, text: '過期回覆' })
  await opening
  assert.equal(state.detail, null)
  assert.equal(state.selectedId, null)

  loader.dispose()
  assert.equal(listings[2].signal.aborted, true)
  listings[2].reject(new Error('已取消'))
  await changingDate
  assert.equal(state.listStatus, 'loading')
})

test('無資料是空清單，讀取錯誤與明細識別不符有各自錯誤狀態', async () => {
  const state = {}
  const loader = createInvestmentReportLoader({
    list: async date => {
      if (date === '2026-12-10') throw new Error('Network error')
      return listingWith()
    },
    detail: async () => ({ id: 100 })
  }, state)
  await loader.list('2026-12-10')
  assert.equal(state.listStatus, 'error')
  await loader.list('2026-12-11')
  assert.equal(state.listStatus, 'ready')
  assert.deepEqual(state.listing, listingWith())
  await loader.open(55)
  assert.equal(state.detailStatus, 'error')
  assert.equal(state.detail, null)
})

test('導覽僅限管理員，列表和正文透過 BFF，報告正文不進入應用程式的 DOM', () => {
  const source = path => readFileSync(new URL(path, import.meta.url), 'utf8')
  assert.match(source('../App.vue'), /path: '\/investment-reports', title: '投資報告'[^\n]*requiresAdmin: true/)
  assert.match(source('../router/index.js'), /path: '\/investment-reports',[\s\S]*?meta: \{ title: '投資報告',[^\n]*requiresAdmin: true/)
  assert.match(source('../api/index.js'), /api\.get\('\/bff\/investment-reports', \{ params: \{ date \}, signal/)
  assert.match(source('../api/index.js'), /api\.get\('\/bff\/investment-reports\/' \+ encodeURIComponent\(id\), \{ signal/)
  const view = source('../views/InvestmentReportsView.vue')
  assert.match(view, /<iframe[\s\S]*?:srcdoc="reportDocument"\s+sandbox=""\s+referrerpolicy="no-referrer"/)
  assert.match(view, /<pre v-else class="report-text">\{\{ state\.detail\.text \}\}/)
  assert.match(view, /v-for="session in state.listing.sessions"/)
  assert.match(view, /v-for="\{ report, original \} in state.listing.appendices"/)
  assert.match(view, /未找到原報告/)
  assert.doesNotMatch(view, /v-html|runKey/)
  assert.doesNotMatch(source('./investmentReports.js'), /runKey/)
  assert.match(source('./investmentReports.js'), /createElement\('template'\)/)
  assert.match(source('./investmentReports.js'), /default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'/)
})
