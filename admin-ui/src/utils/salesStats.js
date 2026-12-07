/**
 * 销售统计纯计算与格式化工具（供页面与 Node 逻辑测试共用）。
 */

export function formatFenToYuan(fen) {
  const num = Number(fen)
  if (!Number.isFinite(num)) return '¥0.00'
  const sign = num < 0 ? '-' : ''
  const absYuan = (Math.abs(num) / 100).toFixed(2)
  const [intPart, decPart] = absYuan.split('.')
  const withCommas = intPart.replace(/\B(?=(\d{3})+(?!\d))/g, ',')
  return `${sign}¥${withCommas}.${decPart}`
}

export function formatRate(rate) {
  const num = Number(rate)
  if (!Number.isFinite(num)) return '0.00%'
  return `${num.toFixed(2)}%`
}

export function rateTagColor(rate, kind = 'deal') {
  const num = Number(rate) || 0
  if (kind === 'deal') {
    if (num >= 70) return 'green'
    if (num >= 40) return 'orange'
    return 'red'
  }
  // refund / badOrder: 越低越好
  if (num <= 5) return 'green'
  if (num <= 15) return 'orange'
  return 'red'
}

export function computeMonthlyBars(monthlySales = []) {
  if (!Array.isArray(monthlySales) || monthlySales.length === 0) return []
  const maxVal = monthlySales.reduce((max, item) => {
    const gross = Number(item?.grossRevenueAmount) || 0
    const net = Number(item?.netRevenueAmount) || 0
    return Math.max(max, gross, net)
  }, 0)
  return monthlySales.map((item) => {
    const gross = Number(item?.grossRevenueAmount) || 0
    const net = Number(item?.netRevenueAmount) || 0
    const refunded = Number(item?.refundedAmount) || 0
    return {
      ...item,
      grossRevenueAmount: gross,
      netRevenueAmount: net,
      refundedAmount: refunded,
      grossHeightPct: maxVal > 0 ? Math.max(gross > 0 ? 4 : 0, Math.round((gross / maxVal) * 100)) : 0,
      netHeightPct: maxVal > 0 ? Math.max(net > 0 ? 4 : 0, Math.round((net / maxVal) * 100)) : 0
    }
  })
}

export function buildStatsQueryParams({ dateRange, months, keyword, sortBy, page, size } = {}) {
  const params = {}
  if (Array.isArray(dateRange) && dateRange.length === 2 && dateRange[0] && dateRange[1]) {
    params.startTime = typeof dateRange[0].format === 'function' ? dateRange[0].format('YYYY-MM-DD') : String(dateRange[0])
    params.endTime = typeof dateRange[1].format === 'function' ? dateRange[1].format('YYYY-MM-DD') : String(dateRange[1])
  }
  if (months != null) params.months = months
  if (typeof keyword === 'string' && keyword.trim()) params.keyword = keyword.trim()
  if (sortBy) params.sortBy = sortBy
  if (page != null) params.page = page
  if (size != null) params.size = size
  return params
}
