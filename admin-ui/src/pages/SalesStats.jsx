import { useEffect, useMemo, useState } from 'react'
import {
  Alert, Button, Card, Col, DatePicker, Empty, Input, Progress, Radio, Row,
  Select, Space, Spin, Statistic, Table, Tag, Tooltip, Typography
} from 'antd'
import dayjs from 'dayjs'
import salesStatsApi from '@/api/salesStats'
import {
  buildStatsQueryParams, computeMonthlyBars, formatFenToYuan, formatRate, rateTagColor
} from '@/utils/salesStats'

const SORT_OPTIONS = [
  { value: 'grossRevenue', label: '按销售额降序' },
  { value: 'netRevenue', label: '按净收入降序' },
  { value: 'totalOrders', label: '按总下单数降序' },
  { value: 'dealRate', label: '按成交率降序' },
  { value: 'refundRate', label: '按退单率降序' },
  { value: 'badOrderRate', label: '按坏单率降序' }
]

const MONTH_OPTIONS = [
  { value: 6, label: '近 6 个月' },
  { value: 12, label: '近 12 个月' },
  { value: 24, label: '近 24 个月' }
]

export default function SalesStats() {
  const [dateRange, setDateRange] = useState(null)
  const [months, setMonths] = useState(12)
  const [overviewLoading, setOverviewLoading] = useState(false)
  const [overview, setOverview] = useState({ summary: {}, monthlySales: [], channelRevenue: [] })
  const [monthlyView, setMonthlyView] = useState('chart')

  const [keyword, setKeyword] = useState('')
  const [sortBy, setSortBy] = useState('grossRevenue')
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(10)
  const [productTotal, setProductTotal] = useState(0)
  const [products, setProducts] = useState([])
  const [productLoading, setProductLoading] = useState(false)

  const loadOverview = (nextRange = dateRange, nextMonths = months) => {
    setOverviewLoading(true)
    const params = buildStatsQueryParams({ dateRange: nextRange, months: nextMonths })
    salesStatsApi.overview(params)
      .then((res) => {
        setOverview(res.data || { summary: {}, monthlySales: [], channelRevenue: [] })
      })
      .catch(() => {
        setOverview({ summary: {}, monthlySales: [], channelRevenue: [] })
      })
      .finally(() => setOverviewLoading(false))
  }

  const loadProducts = (nextPage = page, nextSize = size, nextRange = dateRange, nextKeyword = keyword, nextSortBy = sortBy) => {
    setProductLoading(true)
    const params = buildStatsQueryParams({
      dateRange: nextRange,
      keyword: nextKeyword,
      sortBy: nextSortBy,
      page: nextPage,
      size: nextSize
    })
    salesStatsApi.products(params)
      .then((res) => {
        const data = res.data || {}
        setProducts(data.records || [])
        setProductTotal(data.total || 0)
        setPage(data.page || nextPage)
        setSize(data.size || nextSize)
      })
      .catch(() => {
        setProducts([])
        setProductTotal(0)
      })
      .finally(() => setProductLoading(false))
  }

  useEffect(() => {
    loadOverview(null, 12)
    loadProducts(1, 10, null, '', 'grossRevenue')
  }, [])

  const applyFilter = (nextRange = dateRange, nextMonths = months) => {
    loadOverview(nextRange, nextMonths)
    loadProducts(1, size, nextRange, keyword, sortBy)
  }

  const applyQuickRange = (preset) => {
    let nextRange = null
    if (preset === '30d') {
      nextRange = [dayjs().subtract(29, 'day'), dayjs()]
    } else if (preset === 'year') {
      nextRange = [dayjs().startOf('year'), dayjs()]
    }
    setDateRange(nextRange)
    applyFilter(nextRange, months)
  }

  const resetAll = () => {
    setDateRange(null)
    setMonths(12)
    setKeyword('')
    setSortBy('grossRevenue')
    loadOverview(null, 12)
    loadProducts(1, size, null, '', 'grossRevenue')
  }

  const summary = overview.summary || {}
  const monthlyBars = useMemo(() => computeMonthlyBars(overview.monthlySales || []), [overview.monthlySales])
  const channelRevenue = overview.channelRevenue || []

  const monthlyColumns = [
    { title: '月份', dataIndex: 'month', width: 100 },
    { title: '下单数', dataIndex: 'totalOrderCount', width: 85, align: 'right' },
    { title: '成交数', dataIndex: 'paidOrderCount', width: 85, align: 'right' },
    { title: '退单数', dataIndex: 'refundedOrderCount', width: 85, align: 'right' },
    { title: '坏单数', dataIndex: 'badOrderCount', width: 85, align: 'right' },
    { title: '月销售额', width: 120, align: 'right', render: (_, r) => formatFenToYuan(r.grossRevenueAmount) },
    { title: '月退款额', width: 110, align: 'right', render: (_, r) => <span style={{ color: '#cf1322' }}>{formatFenToYuan(r.refundedAmount)}</span> },
    { title: '月净收入', width: 120, align: 'right', render: (_, r) => <strong>{formatFenToYuan(r.netRevenueAmount)}</strong> },
    { title: '成交率', width: 95, align: 'right', render: (_, r) => <Tag color={rateTagColor(r.dealRate, 'deal')}>{formatRate(r.dealRate)}</Tag> },
    { title: '退单率', width: 95, align: 'right', render: (_, r) => <Tag color={rateTagColor(r.refundRate, 'refund')}>{formatRate(r.refundRate)}</Tag> },
    { title: '坏单率', width: 95, align: 'right', render: (_, r) => <Tag color={rateTagColor(r.badOrderRate, 'bad')}>{formatRate(r.badOrderRate)}</Tag> }
  ]

  const productColumns = [
    {
      title: '商品信息',
      width: 240,
      render: (_, r) => (
        <div>
          <div style={{ fontWeight: 500, color: '#262626' }}>{r.productTitle || `商品 #${r.productId}`}</div>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            SKU #{r.productId}{r.skuSpecText ? ` · ${r.skuSpecText}` : ''}
          </Typography.Text>
        </div>
      )
    },
    {
      title: '订单数（下单/成交）',
      width: 145,
      align: 'right',
      render: (_, r) => `${r.totalOrderCount || 0} / ${r.paidOrderCount || 0}`
    },
    {
      title: '件数（下单/成交/退）',
      width: 160,
      align: 'right',
      render: (_, r) => `${r.orderedQty || 0} / ${r.paidQty || 0} / ${r.refundedQty || 0}`
    },
    {
      title: '成交率',
      width: 95,
      align: 'right',
      render: (_, r) => <Tag color={rateTagColor(r.dealRate, 'deal')}>{formatRate(r.dealRate)}</Tag>
    },
    {
      title: '退单率',
      width: 110,
      align: 'right',
      render: (_, r) => (
        <Tooltip title={`退单数 ${r.refundedOrderCount || 0} / 成交订单数 ${r.paidOrderCount || 0}`}>
          <Tag color={rateTagColor(r.refundRate, 'refund')}>{formatRate(r.refundRate)}</Tag>
        </Tooltip>
      )
    },
    {
      title: '坏单率',
      width: 110,
      align: 'right',
      render: (_, r) => (
        <Tooltip title={`未支付关单 ${r.unpaidClosedOrderCount || 0} + 全额退单 ${r.fullRefundedOrderCount || 0} = ${r.badOrderCount || 0} / 总下单 ${r.totalOrderCount || 0}`}>
          <Tag color={rateTagColor(r.badOrderRate, 'bad')}>{formatRate(r.badOrderRate)}</Tag>
        </Tooltip>
      )
    },
    {
      title: '销售额',
      width: 120,
      align: 'right',
      render: (_, r) => formatFenToYuan(r.grossRevenueAmount)
    },
    {
      title: '退款额',
      width: 110,
      align: 'right',
      render: (_, r) => <span style={{ color: '#cf1322' }}>{formatFenToYuan(r.refundedAmount)}</span>
    },
    {
      title: '净收入',
      width: 120,
      align: 'right',
      render: (_, r) => <strong style={{ color: '#1677ff' }}>{formatFenToYuan(r.netRevenueAmount)}</strong>
    }
  ]

  return (
    <div>
      {/* 顶部筛选栏 */}
      <Card size="small">
        <Space wrap align="center" style={{ width: '100%', justifyContent: 'space-between' }}>
          <Space wrap>
            <DatePicker.RangePicker
              value={dateRange}
              onChange={(vals) => {
                setDateRange(vals)
                applyFilter(vals, months)
              }}
              placeholder={['开始日期', '结束日期']}
            />
            <Button onClick={() => applyQuickRange('30d')}>近 30 天</Button>
            <Button onClick={() => applyQuickRange('year')}>今年以来</Button>
            <Button onClick={() => applyQuickRange('all')}>全部时间</Button>
            <Select
              value={months}
              options={MONTH_OPTIONS}
              style={{ width: 120 }}
              onChange={(val) => {
                setMonths(val)
                loadOverview(dateRange, val)
              }}
            />
          </Space>
          <Space>
            <Button type="primary" onClick={() => applyFilter(dateRange, months)}>刷新统计</Button>
            <Button onClick={resetAll}>重置</Button>
          </Space>
        </Space>
      </Card>

      {/* 收入统计 & 核心指标总览 */}
      <Spin spinning={overviewLoading}>
        <Row gutter={[16, 16]} style={{ marginTop: 16 }}>
          <Col xs={24} sm={12} lg={6}>
            <Card size="small">
              <Statistic
                title="净收入（实付 - 已退）"
                value={formatFenToYuan(summary.netRevenueAmount)}
                valueStyle={{ color: '#1677ff', fontWeight: 600 }}
              />
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                成交总额：{formatFenToYuan(summary.grossRevenueAmount)}
              </Typography.Text>
            </Card>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Card size="small">
              <Statistic
                title="累计已退款"
                value={formatFenToYuan(summary.refundedAmount)}
                valueStyle={{ color: '#cf1322', fontWeight: 600 }}
              />
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                退款中冻结：{formatFenToYuan(summary.refundFrozenAmount)}
              </Typography.Text>
            </Card>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Card size="small">
              <Statistic
                title="客单价（笔均成交额）"
                value={formatFenToYuan(summary.avgOrderAmount)}
                valueStyle={{ fontWeight: 600 }}
              />
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                成交 {summary.paidOrderCount || 0} 单 / 共下单 {summary.totalOrderCount || 0} 单
              </Typography.Text>
            </Card>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Card size="small">
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
                <Typography.Text type="secondary">成交 / 退单 / 坏单率</Typography.Text>
              </div>
              <Space size={6} wrap>
                <Tooltip title={`成交订单 ${summary.paidOrderCount || 0} / 总下单 ${summary.totalOrderCount || 0}`}>
                  <Tag color={rateTagColor(summary.dealRate, 'deal')}>成交 {formatRate(summary.dealRate)}</Tag>
                </Tooltip>
                <Tooltip title={`发生退款订单 ${summary.refundedOrderCount || 0} / 成交订单 ${summary.paidOrderCount || 0}`}>
                  <Tag color={rateTagColor(summary.refundRate, 'refund')}>退单 {formatRate(summary.refundRate)}</Tag>
                </Tooltip>
                <Tooltip title={`未支付关单 ${summary.unpaidClosedOrderCount || 0} + 全额退单 ${summary.fullRefundedOrderCount || 0} = ${summary.badOrderCount || 0} / 总下单 ${summary.totalOrderCount || 0}`}>
                  <Tag color={rateTagColor(summary.badOrderRate, 'bad')}>坏单 {formatRate(summary.badOrderRate)}</Tag>
                </Tooltip>
              </Space>
              <div style={{ marginTop: 6 }}>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  下单总额：{formatFenToYuan(summary.totalOrderAmount)}
                </Typography.Text>
              </div>
            </Card>
          </Col>
        </Row>

        {/* 月销售额趋势 + 支付渠道收入构成 */}
        <Row gutter={[16, 16]} style={{ marginTop: 16 }}>
          <Col xs={24} xl={16}>
            <Card
              title="月销售额与收入趋势"
              extra={(
                <Radio.Group size="small" value={monthlyView} onChange={(e) => setMonthlyView(e.target.value)}>
                  <Radio.Button value="chart">柱状图</Radio.Button>
                  <Radio.Button value="table">明细表</Radio.Button>
                </Radio.Group>
              )}
            >
              {monthlyBars.length === 0 ? (
                <Empty description="暂无月度销售数据" />
              ) : monthlyView === 'chart' ? (
                <div>
                  <Space size={16} style={{ marginBottom: 12, fontSize: 12, color: '#595959' }}>
                    <span><span style={{ display: 'inline-block', width: 10, height: 10, borderRadius: 2, background: '#1677ff', marginRight: 6 }} />月销售额</span>
                    <span><span style={{ display: 'inline-block', width: 10, height: 10, borderRadius: 2, background: '#52c41a', marginRight: 6 }} />月净收入</span>
                  </Space>
                  <div style={{ display: 'flex', alignItems: 'flex-end', gap: 8, height: 220, padding: '12px 4px 4px', borderBottom: '1px solid #f0f0f0', overflowX: 'auto' }}>
                    {monthlyBars.map((m) => (
                      <Tooltip
                        key={m.month}
                        title={(
                          <div style={{ fontSize: 12, lineHeight: 1.7 }}>
                            <div style={{ fontWeight: 600, marginBottom: 2 }}>{m.month}</div>
                            <div>下单 {m.totalOrderCount} 单 · 成交 {m.paidOrderCount} 单</div>
                            <div>月销售额：{formatFenToYuan(m.grossRevenueAmount)}</div>
                            <div>月退款额：{formatFenToYuan(m.refundedAmount)}</div>
                            <div>月净收入：{formatFenToYuan(m.netRevenueAmount)}</div>
                            <div>成交率 {formatRate(m.dealRate)} · 退单率 {formatRate(m.refundRate)} · 坏单率 {formatRate(m.badOrderRate)}</div>
                          </div>
                        )}
                      >
                        <div style={{ flex: '1 0 42px', display: 'flex', flexDirection: 'column', alignItems: 'center', height: '100%', justifyContent: 'flex-end', cursor: 'pointer' }}>
                          <div style={{ display: 'flex', alignItems: 'flex-end', gap: 3, height: 168, width: '100%', justifyContent: 'center' }}>
                            <div style={{ width: 12, height: `${m.grossHeightPct}%`, background: '#1677ff', borderRadius: '3px 3px 0 0', transition: 'height .25s' }} />
                            <div style={{ width: 12, height: `${m.netHeightPct}%`, background: '#52c41a', borderRadius: '3px 3px 0 0', transition: 'height .25s' }} />
                          </div>
                          <div style={{ marginTop: 6, fontSize: 11, color: '#595959', whiteSpace: 'nowrap' }}>{m.month.slice(2)}</div>
                        </div>
                      </Tooltip>
                    ))}
                  </div>
                </div>
              ) : (
                <Table
                  rowKey="month"
                  size="small"
                  columns={monthlyColumns}
                  dataSource={monthlyBars}
                  pagination={false}
                  scroll={{ x: 900 }}
                />
              )}
            </Card>
          </Col>

          <Col xs={24} xl={8}>
            <Card title="支付渠道收入构成" style={{ height: '100%' }}>
              {channelRevenue.length === 0 ? (
                <Empty description="暂无已支付渠道数据" />
              ) : (
                <Space direction="vertical" size={16} style={{ width: '100%' }}>
                  {channelRevenue.map((ch) => (
                    <div key={ch.paymentType}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 4 }}>
                        <span style={{ fontWeight: 500 }}>{ch.paymentType}（{ch.paidOrderCount} 单）</span>
                        <strong>{formatFenToYuan(ch.grossRevenueAmount)}</strong>
                      </div>
                      <Progress percent={Number(ch.revenueShare) || 0} size="small" format={(p) => `${Number(p).toFixed(1)}%`} />
                      <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12, color: '#8c8c8c' }}>
                        <span>已退：{formatFenToYuan(ch.refundedAmount)}</span>
                        <span>净收入：{formatFenToYuan(ch.netRevenueAmount)}</span>
                      </div>
                    </div>
                  ))}
                </Space>
              )}
            </Card>
          </Col>
        </Row>
      </Spin>

      {/* 商品维度：成交率 / 退单率 / 坏单率 / 销售额排行 */}
      <Card
        title="商品销售统计（成交率 / 退单率 / 坏单率 / 销售额）"
        style={{ marginTop: 16 }}
        extra={(
          <Space wrap>
            <Input.Search
              allowClear
              placeholder="搜索商品名称或规格"
              value={keyword}
              onChange={(e) => setKeyword(e.target.value)}
              onSearch={(val) => loadProducts(1, size, dateRange, val, sortBy)}
              style={{ width: 220 }}
            />
            <Select
              value={sortBy}
              options={SORT_OPTIONS}
              style={{ width: 150 }}
              onChange={(val) => {
                setSortBy(val)
                loadProducts(1, size, dateRange, keyword, val)
              }}
            />
          </Space>
        )}
      >
        <Table
          rowKey="productId"
          loading={productLoading}
          columns={productColumns}
          dataSource={products}
          scroll={{ x: 1120 }}
          pagination={{
            current: page,
            pageSize: size,
            total: productTotal,
            showSizeChanger: true,
            showTotal: (t) => `共 ${t} 个商品 SKU`,
            onChange: (nextPage, nextSize) => loadProducts(nextPage, nextSize, dateRange, keyword, sortBy)
          }}
        />
      </Card>

      {/* 统计口径说明 */}
      <Alert
        style={{ marginTop: 16 }}
        type="info"
        showIcon
        message="统计口径说明"
        description="成交率 = 已支付订单数 / 总下单数；退单率 = 发生成功退款的已支付订单数 / 已支付订单数；坏单率 = (未支付关单数 + 全额退款单数) / 总下单数；月销售额 = 当月已支付订单实付总额；净收入 = 实付总额 - 累计已退款额。"
      />
    </div>
  )
}
