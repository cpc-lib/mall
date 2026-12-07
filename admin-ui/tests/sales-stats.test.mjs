import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildStatsQueryParams,
  computeMonthlyBars,
  formatFenToYuan,
  formatRate,
  rateTagColor
} from '../src/utils/salesStats.js'

test('formatFenToYuan formats currency with thousands separators and handles invalid values', () => {
  assert.equal(formatFenToYuan(0), '¥0.00')
  assert.equal(formatFenToYuan(1234567), '¥12,345.67')
  assert.equal(formatFenToYuan(-500), '-¥5.00')
  assert.equal(formatFenToYuan(null), '¥0.00')
  assert.equal(formatFenToYuan('not-a-number'), '¥0.00')
})

test('formatRate and rateTagColor apply consistent thresholds for deal/refund/bad rates', () => {
  assert.equal(formatRate(82.5), '82.50%')
  assert.equal(formatRate(undefined), '0.00%')
  assert.equal(rateTagColor(75, 'deal'), 'green')
  assert.equal(rateTagColor(50, 'deal'), 'orange')
  assert.equal(rateTagColor(20, 'deal'), 'red')
  assert.equal(rateTagColor(3, 'refund'), 'green')
  assert.equal(rateTagColor(10, 'refund'), 'orange')
  assert.equal(rateTagColor(25, 'bad'), 'red')
})

test('computeMonthlyBars normalizes bar heights and handles all-zero datasets safely', () => {
  const zeroBars = computeMonthlyBars([{ month: '2026-01', grossRevenueAmount: 0, netRevenueAmount: 0 }])
  assert.equal(zeroBars[0].grossHeightPct, 0)
  assert.equal(zeroBars[0].netHeightPct, 0)

  const bars = computeMonthlyBars([
    { month: '2026-01', grossRevenueAmount: 10000, netRevenueAmount: 8000, refundedAmount: 2000 },
    { month: '2026-02', grossRevenueAmount: 5000, netRevenueAmount: 5000, refundedAmount: 0 }
  ])
  assert.equal(bars[0].grossHeightPct, 100)
  assert.equal(bars[0].netHeightPct, 80)
  assert.equal(bars[1].grossHeightPct, 50)
  assert.equal(bars[1].netHeightPct, 50)
})

test('buildStatsQueryParams formats dayjs-like ranges and strips blank keywords', () => {
  const fakeDay = (s) => ({ format: () => s })
  const params = buildStatsQueryParams({
    dateRange: [fakeDay('2026-01-01'), fakeDay('2026-03-31')],
    months: 12,
    keyword: '  耳机  ',
    sortBy: 'dealRate',
    page: 2,
    size: 20
  })
  assert.deepEqual(params, {
    startTime: '2026-01-01',
    endTime: '2026-03-31',
    months: 12,
    keyword: '耳机',
    sortBy: 'dealRate',
    page: 2,
    size: 20
  })

  const minimal = buildStatsQueryParams({ keyword: '   ' })
  assert.deepEqual(minimal, {})
})
