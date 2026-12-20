export const EXCHANGE_RATE_CURRENCIES = Object.freeze([
  Object.freeze({ code: 'TWD', label: '台幣 TWD' }),
  Object.freeze({ code: 'USD', label: '美元 USD' }),
  Object.freeze({ code: 'JPY', label: '日圓 JPY' }),
  Object.freeze({ code: 'KRW', label: '韓圓 KRW' }),
  Object.freeze({ code: 'CNY', label: '人民幣 CNY' })
])

export const EXCHANGE_RATE_MONTH_OPTIONS = Object.freeze([
  Object.freeze({ months: 1, label: '1月' }),
  Object.freeze({ months: 3, label: '3月' }),
  Object.freeze({ months: 6, label: '6月' }),
  Object.freeze({ months: 12, label: '1年' }),
  Object.freeze({ months: 24, label: '2年' }),
  Object.freeze({ months: 36, label: '3年' }),
  Object.freeze({ months: 60, label: '5年' }),
  Object.freeze({ months: 120, label: '全部' })
])

export function currencyLabel(code) {
  return EXCHANGE_RATE_CURRENCIES.find(currency => currency.code === code)?.label ?? code
}

export function pairTitle(base, quote) {
  return `${base}/${quote}`
}

export function formatPairRate(value, base, quote, { fullPrecision = false } = {}) {
  if (value == null || value === '') return '—'
  const amount = Number(value)
  if (!Number.isFinite(amount)) return '—'

  const isLegacyUsdTwd = base === 'USD' && quote === 'TWD'
  const displayPrecision = amount < 0.01 ? 8 : 6
  const maximumFractionDigits = isLegacyUsdTwd ? 4 : fullPrecision || amount < 0.0001 ? 10 : displayPrecision
  return new Intl.NumberFormat('zh-TW', {
    useGrouping: true,
    maximumFractionDigits,
    ...(isLegacyUsdTwd && { minimumFractionDigits: 4 })
  }).format(amount)
}

/** Request generations prevent a late response from an earlier selection replacing current data. */
export function createRequestGeneration() {
  let generation = 0
  return Object.freeze({
    next: () => ++generation,
    isCurrent: candidate => candidate === generation,
    invalidate: () => ++generation
  })
}
