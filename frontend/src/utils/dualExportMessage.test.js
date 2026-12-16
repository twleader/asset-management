import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { driveSyncHint, dualExportNotice } from './dualExportMessage.js'

const local = { jsonPath: '/data/report.json', xlsxPath: '/data/report.xlsx' }
const uploaded = 'json 成功：Drive:報表/report.json'

test('本機兩個路徑都列出，Drive 關閉或只傳 JSON 成功皆正確顯示', () => {
  const off = dualExportNotice({ ...local, gdriveStatus: null })
  assert.equal(off.type, 'success')
  assert.doesNotMatch(off.message, /Google Drive|null/)
  const on = dualExportNotice({ ...local, prefix: '輸出 3 筆、入庫 1 筆', gdriveStatus: uploaded })
  assert.equal(on.type, 'success')
  assert.match(on.message, /輸出 3 筆、入庫 1 筆/)
  assert.ok(on.message.includes(uploaded))
  for (const result of [on, off]) {
    assert.ok(result.message.includes(local.jsonPath))
    assert.ok(result.message.includes(local.xlsxPath))
  }
})

test('JSON 同步失敗、跳過、逾時與未定狀態不可算成功，仍保留兩個本機路徑', () => {
  for (const [gdriveStatus, expected] of [
    ['json 失敗：無法確認是否成功', 'warning'],
    ['json 跳過：未設定資料夾', 'warning'],
    ['json 略過：未產出', 'warning'],
    ['跳過：未取得權限', 'warning'],
    ['json 逾時（45 秒）：下一輪確認', 'info'],
    ['json 暫時未上傳：速率限制', 'info'],
    ['尚未確認成功', 'info']
  ]) {
    const result = dualExportNotice({ ...local, gdriveStatus })
    assert.equal(result.type, expected, gdriveStatus)
    for (const detail of [local.jsonPath, local.xlsxPath, gdriveStatus]) {
      assert.ok(result.message.includes(detail))
    }
  }
})

test('Excel 缺檔仍顯示 JSON 的同步狀態，JSON 缺檔也不隱藏本機 Excel', () => {
  for (const gdriveStatus of [uploaded, 'json 失敗：無法上傳']) {
    const result = dualExportNotice({ jsonPath: local.jsonPath, xlsxPath: null, gdriveStatus })
    assert.equal(result.type, 'warning')
    assert.match(result.message, /report\.json.*Excel.*未產出/)
    assert.ok(result.message.includes(gdriveStatus))
    assert.doesNotMatch(result.message, /null/)
  }
  const result = dualExportNotice({ jsonPath: ' ', xlsxPath: local.xlsxPath, gdriveStatus: 'json 略過：未產出' })
  assert.equal(result.type, 'warning')
  assert.match(result.message, /report\.xlsx.*JSON.*未產出.*略過/)
  const missing = dualExportNotice({ prefix: '2027 年', localStatus: '無日曆', gdriveStatus: 'json 略過：無日曆' })
  assert.equal(missing.type, 'warning')
  assert.match(missing.message, /2027 年.*無日曆.*json 略過/)
  assert.doesNotMatch(missing.message, /已匯出|null/)
})

test('歷史雙檔同步僅在兩種格式都成功時顯示成功', () => {
  for (const [gdriveStatus, expected] of [
    ['xlsx 成功：A／json 成功：B', 'success'],
    ['xlsx 失敗：A／json 成功：B', 'warning'],
    ['xlsx 成功：A／json 跳過：B', 'warning'],
    ['xlsx 成功：A／json 逾時', 'info']
  ]) {
    assert.equal(dualExportNotice({ ...local, gdriveStatus }).type, expected, gdriveStatus)
  }
})

test('十個匯出頁共用上傳說明與結果判定', () => {
  assert.match(driveSyncHint, /本機保留 JSON 和 Excel.*Google Drive.*只上傳 JSON/)
  for (const name of [
    'AssetHistory', 'RealizedGain', 'ExchangeRate', 'GdpTwse', 'CommodityPrice',
    'Transaction', 'TradingRadar', 'TradingCalendar', 'StockAlert', 'CrawlerData'
  ]) {
    const view = readFileSync(new URL(`../views/${name}View.vue`, import.meta.url), 'utf8')
    assert.match(view, /{{ driveSyncHint }}/, name)
    assert.match(view, /showDualExportResult\(\{/, name)
    assert.doesNotMatch(view, /兩份都會上傳|一併上傳|再上傳一份同樣的檔案/, name)
  }
})
