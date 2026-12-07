import { useCallback, useEffect, useState } from 'react'
import { Button, Card, Col, Progress, Row, Space, Statistic, Table, Tag, Typography, message } from 'antd'
import { useNavigate } from 'react-router-dom'
import salesStatsApi from '@/api/salesStats'
import shipmentApi from '@/api/shipment'
import refundApplyApi from '@/api/refundApply'
import { autoRunAllChannels, listImports } from '@/api/reconciliation'
import { formatFenToYuan, formatRate } from '@/utils/salesStats'

const { Title, Text } = Typography

export default function Dashboard() {
  const nav = useNavigate()
  const [loading, setLoading] = useState(false)
  const [overview, setOverview] = useState(null)
  const [waitShipCount, setWaitShipCount] = useState(0)
  const [pendingRefundCount, setPendingRefundCount] = useState(0)
  const [recentImports, setRecentImports] = useState([])
  const [runningAutoReconcile, setRunningAutoReconcile] = useState(false)
  const [refreshingDaily, setRefreshingDaily] = useState(false)

  const loadAll = useCallback(async () => {
    setLoading(true)
    try {
      const [ovRes, shipRes, refRes, impRes] = await Promise.allSettled([
        salesStatsApi.overview({ months: 6 }),
        shipmentApi.waitShipList(1, 1),
        refundApplyApi.all(1, 50),
        listImports({ page: 1, size: 8 })
      ])
      if (ovRes.status === 'fulfilled') setOverview(ovRes.value?.data || null)
      if (shipRes.status === 'fulfilled') {
        const d = shipRes.value?.data
        setWaitShipCount(Number(d?.total ?? (Array.isArray(d?.records) ? d.records.length : 0)))
      }
      if (refRes.status === 'fulfilled') {
        const recs = refRes.value?.data?.records || refRes.value?.data || []
        const pending = Array.isArray(recs)
          ? recs.filter(r => r.status === 'APPLYING' || r.applyStatus === 'PENDING').length
          : 0
        setPendingRefundCount(pending)
      }
      if (impRes.status === 'fulfilled') {
        setRecentImports(impRes.value?.data?.records || [])
      }
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    loadAll()
  }, [loadAll])

  const handleAutoReconcile = async () => {
    setRunningAutoReconcile(true)
    try {
      const res = await autoRunAllChannels()
      const items = res?.data || []
      const failed = items.filter(i => i.status === 'FAILED').length
      message.success(`多渠道自动对账完成（共 ${items.length} 个渠道，失败 ${failed} 个）`)
      loadAll()
    } catch (e) {
      message.error(e?.message || '自动对账触发失败')
    } finally {
      setRunningAutoReconcile(false)
    }
  }

  const handleRefreshDaily = async () => {
    setRefreshingDaily(true)
    try {
      await salesStatsApi.refreshDaily()
      message.success('销售统计 CQRS 日聚合宽表刷新完成')
      loadAll()
    } catch (e) {
      message.error(e?.message || '宽表刷新失败')
    } finally {
      setRefreshingDaily(false)
    }
  }

  const unbalancedCount = recentImports.filter(i => i.balanced === false || Number(i.openDiscrepancyCount || 0) > 0).length
  const channels = overview?.channelRevenues || []

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card styles={{ body: { padding: '16px 20px' } }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
          <div>
            <Title level={4} style={{ margin: 0 }}>经营驾驶舱</Title>
            <Text type="secondary">聚合核心交易收入、多币种渠道构成、待办履约与多渠道对账巡检</Text>
          </div>
          <Space wrap>
            <Button onClick={loadAll} loading={loading}>刷新数据</Button>
            <Button onClick={handleRefreshDaily} loading={refreshingDaily}>刷新日统计宽表</Button>
            <Button type="primary" onClick={handleAutoReconcile} loading={runningAutoReconcile}>一键全渠道昨日对账</Button>
          </Space>
        </div>
      </Card>

      <Row gutter={[16, 16]}>
        <Col xs={24} sm={12} lg={6}>
          <Card loading={loading}>
            <Statistic title="净收入（成交 - 退款）" value={formatFenToYuan(overview?.netRevenue)} valueStyle={{ color: '#1677ff', fontWeight: 600 }} />
            <Text type="secondary" style={{ fontSize: 12 }}>成交总额 {formatFenToYuan(overview?.grossRevenue)} · 退款 {formatFenToYuan(overview?.refundedAmount)}</Text>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card loading={loading}>
            <Statistic title="整体成交率" value={formatRate(overview?.conversionRate)} valueStyle={{ color: '#52c41a', fontWeight: 600 }} />
            <Progress percent={Math.min(100, Math.round(Number(overview?.conversionRate || 0)))} size="small" showInfo={false} strokeColor="#52c41a" />
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card loading={loading}>
            <Statistic title="退单率" value={formatRate(overview?.refundRate)} valueStyle={{ color: '#faad14', fontWeight: 600 }} />
            <Text type="secondary" style={{ fontSize: 12 }}>已付款订单 {overview?.paidOrders ?? 0} / 总订单 {overview?.totalOrders ?? 0}</Text>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card loading={loading}>
            <Statistic title="坏单率" value={formatRate(overview?.badOrderRate)} valueStyle={{ color: '#ff4d4f', fontWeight: 600 }} />
            <Text type="secondary" style={{ fontSize: 12 }}>客单价 {formatFenToYuan(overview?.avgOrderAmount)}</Text>
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]}>
        <Col xs={24} md={8}>
          <Card hoverable onClick={() => nav('/admin/shipping')}>
            <Statistic title="待发货订单" value={waitShipCount} suffix="单" valueStyle={{ color: waitShipCount > 0 ? '#fa8c16' : '#262626' }} />
            <Text type="secondary">点击前往订单发货处理 →</Text>
          </Card>
        </Col>
        <Col xs={24} md={8}>
          <Card hoverable onClick={() => nav('/admin/refunds')}>
            <Statistic title="待审核退款申请" value={pendingRefundCount} suffix="笔" valueStyle={{ color: pendingRefundCount > 0 ? '#cf1322' : '#262626' }} />
            <Text type="secondary">点击前往退款受理工作台 →</Text>
          </Card>
        </Col>
        <Col xs={24} md={8}>
          <Card hoverable onClick={() => nav('/admin/reconciliation')}>
            <Statistic title="近期不平账批次" value={unbalancedCount} suffix="批" valueStyle={{ color: unbalancedCount > 0 ? '#cf1322' : '#389e0d' }} />
            <Text type="secondary">点击查看多渠道账账核对差异 →</Text>
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <Card
            title="渠道 × 币种收入构成"
            extra={<Button type="link" onClick={() => nav('/admin/sales-stats')}>查看完整报表</Button>}
          >
            <Table
              size="small"
              rowKey={(r, idx) => `${r.paymentType}-${r.currency || 'CNY'}-${idx}`}
              pagination={false}
              dataSource={channels}
              columns={[
                { title: '支付渠道', dataIndex: 'paymentType', key: 'paymentType' },
                { title: '币种', dataIndex: 'currency', key: 'currency', render: v => <Tag color="blue">{v || 'CNY'}</Tag> },
                { title: '成交笔数', dataIndex: 'orderCount', key: 'orderCount' },
                { title: '净收入', dataIndex: 'netRevenue', key: 'netRevenue', render: v => formatFenToYuan(v) }
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card
            title="最近对账批次巡检"
            extra={<Button type="link" onClick={() => nav('/admin/reconciliation')}>进入对账管理</Button>}
          >
            <Table
              size="small"
              rowKey="importNo"
              pagination={false}
              dataSource={recentImports.slice(0, 6)}
              columns={[
                { title: '渠道', dataIndex: 'channelCode', key: 'channelCode', render: v => <Tag>{v || 'WXPAY'}</Tag> },
                { title: '账单日', dataIndex: 'billDate', key: 'billDate' },
                {
                  title: '核对状态',
                  key: 'balanced',
                  render: (_, r) => r.balanced
                    ? <Tag color="success">平账</Tag>
                    : <Tag color="error">不平 ({r.openDiscrepancyCount ?? 0})</Tag>
                }
              ]}
            />
          </Card>
        </Col>
      </Row>
    </Space>
  )
}
