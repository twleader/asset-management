import { ElMessage } from 'element-plus'

export const driveSyncHint = '本機保留 JSON 和 Excel。啟用 Google Drive 同步後，只上傳 JSON。'

/**
 * 十個手動匯出入口共用同一套本機與雲端結果提示。
 * 呼叫頁負責將 API 欄位對到正確的本機格式，例如警示觸發的 path 代表 JSON。
 *
 * @param {object}  r
 * @param {string?} r.jsonPath     `.json` 那一份的落點（該份失敗時為 null）
 * @param {string?} r.xlsxPath     `.xlsx` 那一份的落點（同上）
 * @param {string?} r.gdriveStatus JSON 同步結果，未啟用時為 null，亦接受過去的雙檔狀態
 * @param {string?} r.prefix       呼叫端自己的前綴資訊（警示觸發頁的 r.message），預設無
 * @param {string?} r.localStatus  本機兩份皆未產出時的後端原因；省略時維持舊頁面訊息
 */
export function showDualExportResult({ jsonPath, xlsxPath, gdriveStatus, localStatus, prefix = '' } = {}) {
  const notice = dualExportNotice({ jsonPath, xlsxPath, gdriveStatus, localStatus, prefix })
  return show(notice.type, notice.message)
}

/** 純函式版本供自動測試與畫面共用；不得在呼叫頁另造一套成功／失敗判準。 */
export function dualExportNotice({ jsonPath, xlsxPath, gdriveStatus, localStatus, prefix = '' } = {}) {
  // 判空一律走 trim 後為空字串，一次涵蓋 null／undefined／''——任何分支都不得把 null 印進訊息
  const json = String(jsonPath ?? '').trim()
  const xlsx = String(xlsxPath ?? '').trim()
  const gd = String(gdriveStatus ?? '').trim()
  const head = String(prefix ?? '').trim() ? `${String(prefix).trim()}；` : ''

  const drive = gd ? `；Google Drive：${gd}` : ''
  if (!json && !xlsx) {
    const reason = String(localStatus ?? '').trim() || '本輪未產出任何檔案，請檢查輸出資料夾權限與磁碟空間'
    return notice('warning', `${head}${reason}${drive}`)
  }
  if (!json || !xlsx) {
    return notice('warning',
      `${head}已匯出 ${json || xlsx}，但 ${json ? 'Excel' : 'JSON'} 本輪未產出${drive}`)
  }

  const message = `${head}已匯出 ${json} 與 ${xlsx}${drive}`
  // 只接受明確的成功前綴。歷史雙檔結果仍需兩份都成功，逾時和暫時未上傳保留為提醒。
  const legacySuccess = gd.startsWith('xlsx 成功：') && gd.includes('／json 成功：')
  if (!gd || gd.startsWith('json 成功：') || legacySuccess) return notice('success', message)
  return notice(/失敗|略過|跳過/.test(gd) ? 'warning' : 'info', message)
}

function notice(type, message) {
  return { type, message }
}

/** 訊息含兩個絕對路徑（中文檔名 ＋ 深層子路徑），預設 3 秒讀不完，故延長並開放手動關閉。 */
function show(type, message) {
  ElMessage({ type, message, duration: 8000, showClose: true })
}
