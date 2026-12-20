import test from 'node:test'
import assert from 'node:assert/strict'
import {
  EXCHANGE_RATE_CURRENCIES,
  EXCHANGE_RATE_MONTH_OPTIONS,
  createRequestGeneration,
  formatPairRate,
  pairTitle
} from './exchangeRatePair.js'

test('exchange-rate pair choices cover the five currencies and supported server periods', () => {
  assert.deepEqual(EXCHANGE_RATE_CURRENCIES.map(({ code }) => code), ['TWD', 'USD', 'JPY', 'KRW', 'CNY'])
  assert.deepEqual(EXCHANGE_RATE_MONTH_OPTIONS.map(({ months }) => months), [1, 3, 6, 12, 24, 36, 60, 120])
  assert.equal(EXCHANGE_RATE_MONTH_OPTIONS.at(-1).label, '全部')
  assert.equal(pairTitle('JPY', 'TWD'), 'JPY/TWD')
})

test('pair-rate display keeps the legacy USD/TWD precision and small derived rates readable', () => {
  assert.equal(formatPairRate(31.1, 'USD', 'TWD'), '31.1000')
  assert.equal(formatPairRate(0.0007500378, 'KRW', 'USD'), '0.00075004')
  assert.equal(formatPairRate(0.0000000379, 'TWD', 'KRW'), '0.0000000379')
  assert.equal(formatPairRate(0.0000000379, 'TWD', 'KRW', { fullPrecision: true }), '0.0000000379')
  assert.equal(formatPairRate(null, 'USD', 'TWD'), '—')
  assert.equal(formatPairRate('not-a-rate', 'USD', 'TWD'), '—')
})

test('only the newest pair-query generation can publish a response', () => {
  const requests = createRequestGeneration()
  const olderRequest = requests.next()
  const currentRequest = requests.next()

  assert.equal(requests.isCurrent(olderRequest), false)
  assert.equal(requests.isCurrent(currentRequest), true)
  requests.invalidate()
  assert.equal(requests.isCurrent(currentRequest), false)
})
