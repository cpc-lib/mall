import { useEffect, useState } from 'react'
import {
  Button, Card, DatePicker, Form, Input, InputNumber, message, Modal,
  Popconfirm, Select, Space, Table, Tabs, Tag
} from 'antd'
import marketingApi from '@/api/marketing'
import adminStockApi from '@/api/adminStock'

const fenToYuan = (fen) => `¥${((Number(fen) || 0) / 100).toFixed(2)}`
const fmtTime = (t) => (t ? new Date(t).toLocaleString() : '-')

export default function AdminMarketing() {
  const [coupons, setCoupons] = useState([])
  const [couponTotal, setCouponTotal] = useState(0)
  const [couponPage, setCouponPage] = useState(1)
  const [couponLoading, setCouponLoading] = useState(false)
  const [couponModalOpen, setCouponModalOpen] = useState(false)
  const [couponForm] = Form.useForm()
  const couponTypeWatch = Form.useWatch('couponType', couponForm)
  const scopeTypeWatch = Form.useWatch('scopeType', couponForm)

  const [seckills, setSeckills] = useState([])
  const [seckillTotal, setSeckillTotal] = useState(0)
  const [seckillPage, setSeckillPage] = useState(1)
  const [seckillLoading, setSeckillLoading] = useState(false)
  const [seckillModalOpen, setSeckillModalOpen] = useState(false)
  const [seckillForm] = Form.useForm()
  const [addStockTarget, setAddStockTarget] = useState(null)
  const [addStockDelta, setAddStockDelta] = useState(10)
  const [skuOptions, setSkuOptions] = useState([])

  const loadCoupons = (page = couponPage) => {
    setCouponLoading(true)
    marketingApi.listCoupons({ page, size: 10 })
      .then((res) => {
        const d = res.data || {}
        setCoupons(d.records || [])
        setCouponTotal(d.total || 0)
        setCouponPage(d.page || page)
      })
      .finally(() => setCouponLoading(false))
  }

  const loadSeckills = (page = seckillPage) => {
    setSeckillLoading(true)
    marketingApi.listSeckill({ page, size: 10 })
      .then((res) => {
        const d = res.data || {}
        setSeckills(d.records || [])
        setSeckillTotal(d.total || 0)
        setSeckillPage(d.page || page)
      })
      .finally(() => setSeckillLoading(false))
  }

  useEffect(() => {
    loadCoupons(1)
    loadSeckills(1)
    adminStockApi.listProducts(1, 100).then((r) => {
      const list = r.data?.records || []
      setSkuOptions(list.map((p) => ({
        value: p.id,
        label: `#${p.id} ${p.title}${p.specText ? ` (${p.specText})` : ''} · ${fenToYuan(p.price)} · 可用${p.availableStock}`
      })))
    }).catch(() => {})
  }, [])

  const submitCoupon = async () => {
    const v = await couponForm.validateFields()
    const payload = {
      code: v.code,
      name: v.name,
      couponType: v.couponType,
      minOrderAmount: Math.round((Number(v.minOrderYuan) || 0) * 100),
      discountAmount: v.couponType === 'FULL_REDUCTION' ? Math.round((Number(v.discountYuan) || 0) * 100) : 0,
      discountRate: v.couponType === 'DISCOUNT' ? Number(v.discountRate) : 100,
      maxDiscountAmount: v.maxDiscountYuan ? Math.round(Number(v.maxDiscountYuan) * 100) : null,
      totalQuota: v.totalQuota,
      perUserLimit: v.perUserLimit || 1,
      scopeType: v.scopeType || 'ALL',
      scopeIds: v.scopeType === 'PRODUCT'
        ? (Array.isArray(v.scopeIdList) ? v.scopeIdList.join(',') : (v.scopeIds || ''))
        : v.scopeType === 'CATEGORY'
          ? (typeof v.scopeIds === 'string' ? v.scopeIds.trim() : '')
          : null,
      startTime: v.timeRange[0].format('YYYY-MM-DD HH:mm:ss'),
      endTime: v.timeRange[1].format('YYYY-MM-DD HH:mm:ss')
    }
    await marketingApi.createCoupon(payload)
    message.success('优惠券模板已创建')
    setCouponModalOpen(false)
    couponForm.resetFields()
    loadCoupons(1)
  }

  const toggleCoupon = async (row) => {
    const next = row.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
    await marketingApi.updateCouponStatus(row.id, next)
    message.success('状态已更新')
    loadCoupons(couponPage)
  }

  const submitSeckill = async () => {
    const v = await seckillForm.validateFields()
    const payload = {
      title: v.title,
      productId: v.productId,
      seckillPrice: Math.round(Number(v.seckillPriceYuan) * 100),
      seckillStock: v.seckillStock,
      perUserLimit: v.perUserLimit || 1,
      startTime: v.timeRange[0].format('YYYY-MM-DD HH:mm:ss'),
      endTime: v.timeRange[1].format('YYYY-MM-DD HH:mm:ss')
    }
    await marketingApi.createSeckill(payload)
    message.success('秒杀活动已创建')
    setSeckillModalOpen(false)
    seckillForm.resetFields()
    loadSeckills(1)
  }

  const toggleSeckill = async (row) => {
    const next = row.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
    await marketingApi.updateSeckillStatus(row.id, next)
    message.success('状态已更新')
    loadSeckills(seckillPage)
  }

  const submitAddStock = async () => {
    if (!addStockTarget) return
    const delta = Number(addStockDelta)
    if (!Number.isInteger(delta) || delta <= 0) {
      message.warning('追加配额必须为正整数')
      return
    }
    await marketingApi.addSeckillStock(addStockTarget.id, delta)
    message.success(`已为「${addStockTarget.title}」追加 ${delta} 件配额`)
    setAddStockTarget(null)
    loadSeckills(seckillPage)
  }

  const couponCols = [
    { title: '编码', dataIndex: 'code', width: 120 },
    { title: '名称', dataIndex: 'name', width: 180 },
    {
      title: '类型与面额',
      width: 170,
      render: (_, r) => r.couponType === 'DISCOUNT'
        ? <Tag color="purple">{(r.discountRate / 10).toFixed(1)} 折{r.maxDiscountAmount ? `（封顶${fenToYuan(r.maxDiscountAmount)}）` : ''}</Tag>
        : <Tag color="blue">满 {fenToYuan(r.minOrderAmount)} 减 {fenToYuan(r.discountAmount)}</Tag>
    },
    {
      title: '已领 / 总量',
      width: 110,
      render: (_, r) => `${r.claimedCount || 0} / ${r.totalQuota || 0}`
    },
    { title: '每人限领', dataIndex: 'perUserLimit', width: 90 },
    {
      title: '适用范围',
      width: 150,
      render: (_, r) => r.scopeType === 'PRODUCT'
        ? <Tag color="geekblue">指定商品: {r.scopeIds || '-'}</Tag>
        : r.scopeType === 'CATEGORY'
          ? <Tag color="orange">指定品类: {r.scopeIds || '-'}</Tag>
          : <Tag>全场通用</Tag>
    },
    { title: '有效期', width: 210, render: (_, r) => `${fmtTime(r.startTime)} ~ ${fmtTime(r.endTime)}` },
    {
      title: '状态',
      dataIndex: 'status',
      width: 90,
      render: (s) => <Tag color={s === 'ENABLED' ? 'green' : 'default'}>{s === 'ENABLED' ? '启用' : '停用'}</Tag>
    },
    {
      title: '操作',
      width: 100,
      render: (_, r) => (
        <Popconfirm title={`确认${r.status === 'ENABLED' ? '停用' : '启用'}该优惠券？`} onConfirm={() => toggleCoupon(r)}>
          <Button type="link" size="small">{r.status === 'ENABLED' ? '停用' : '启用'}</Button>
        </Popconfirm>
      )
    }
  ]

  const seckillCols = [
    { title: '活动标题', dataIndex: 'title', width: 180 },
    {
      title: '商品 SKU',
      width: 200,
      render: (_, r) => `#${r.productId} ${r.productTitle || ''}${r.skuSpecText ? ` (${r.skuSpecText})` : ''}`
    },
    {
      title: '秒杀价 / 原价',
      width: 140,
      render: (_, r) => <><strong style={{ color: '#cf1322' }}>{fenToYuan(r.seckillPrice)}</strong> <span style={{ textDecoration: 'line-through', color: '#999', fontSize: 12 }}>{fenToYuan(r.originalPrice)}</span></>
    },
    {
      title: '剩余 / 总配额',
      width: 120,
      render: (_, r) => `${r.availableStock || 0} / ${r.seckillStock || 0}`
    },
    { title: '已抢', dataIndex: 'soldCount', width: 70 },
    { title: '限购', dataIndex: 'perUserLimit', width: 70 },
    { title: '活动时间', width: 210, render: (_, r) => `${fmtTime(r.startTime)} ~ ${fmtTime(r.endTime)}` },
    {
      title: '状态',
      dataIndex: 'status',
      width: 90,
      render: (s) => <Tag color={s === 'ENABLED' ? 'green' : 'default'}>{s === 'ENABLED' ? '启用' : '停用'}</Tag>
    },
    {
      title: '操作',
      width: 150,
      render: (_, r) => (
        <Space size={4}>
          <Button type="link" size="small" onClick={() => { setAddStockTarget(r); setAddStockDelta(10) }}>追加配额</Button>
          <Popconfirm title={`确认${r.status === 'ENABLED' ? '停用' : '启用'}该秒杀活动？`} onConfirm={() => toggleSeckill(r)}>
            <Button type="link" size="small">{r.status === 'ENABLED' ? '停用' : '启用'}</Button>
          </Popconfirm>
        </Space>
      )
    }
  ]

  return (
    <Card title="秒杀与优惠券管理">
      <Tabs
        items={[
          {
            key: 'coupons',
            label: '优惠券模板',
            children: (
              <>
                <Space style={{ marginBottom: 16 }}>
                  <Button type="primary" onClick={() => { couponForm.setFieldsValue({ couponType: 'FULL_REDUCTION', scopeType: 'ALL', minOrderYuan: 50, discountYuan: 10, discountRate: 85, totalQuota: 100, perUserLimit: 1 }); setCouponModalOpen(true) }}>
                    新建优惠券
                  </Button>
                  <Button onClick={() => loadCoupons(couponPage)}>刷新</Button>
                </Space>
                <Table
                  rowKey="id"
                  loading={couponLoading}
                  columns={couponCols}
                  dataSource={coupons}
                  scroll={{ x: 1000 }}
                  pagination={{ current: couponPage, pageSize: 10, total: couponTotal, onChange: loadCoupons }}
                />
              </>
            )
          },
          {
            key: 'seckill',
            label: '限时秒杀活动',
            children: (
              <>
                <Space style={{ marginBottom: 16 }}>
                  <Button type="primary" onClick={() => { seckillForm.setFieldsValue({ seckillStock: 20, perUserLimit: 1 }); setSeckillModalOpen(true) }}>
                    新建秒杀活动
                  </Button>
                  <Button onClick={() => loadSeckills(seckillPage)}>刷新</Button>
                </Space>
                <Table
                  rowKey="id"
                  loading={seckillLoading}
                  columns={seckillCols}
                  dataSource={seckills}
                  scroll={{ x: 1100 }}
                  pagination={{ current: seckillPage, pageSize: 10, total: seckillTotal, onChange: loadSeckills }}
                />
              </>
            )
          }
        ]}
      />

      <Modal title="新建优惠券模板" open={couponModalOpen} onCancel={() => setCouponModalOpen(false)} onOk={submitCoupon} okText="创建" cancelText="取消">
        <Form form={couponForm} layout="vertical">
          <Form.Item label="优惠券编码" name="code" rules={[{ required: true, message: '请输入编码' }]}><Input placeholder="如 SPRING20" /></Form.Item>
          <Form.Item label="优惠券名称" name="name" rules={[{ required: true, message: '请输入名称' }]}><Input placeholder="如 满100减20元" /></Form.Item>
          <Form.Item label="优惠券类型" name="couponType" rules={[{ required: true }]}>
            <Select options={[{ value: 'FULL_REDUCTION', label: '满减券' }, { value: 'DISCOUNT', label: '折扣券' }]} />
          </Form.Item>
          <Form.Item label="使用门槛（元，0 表示无门槛）" name="minOrderYuan" rules={[{ required: true }]}><InputNumber min={0} step={1} style={{ width: '100%' }} /></Form.Item>
          {couponTypeWatch === 'DISCOUNT' ? (
            <>
              <Form.Item label="折扣率（1~99，如 85 表示 8.5 折）" name="discountRate" rules={[{ required: true }]}><InputNumber min={1} max={99} style={{ width: '100%' }} /></Form.Item>
              <Form.Item label="封顶优惠（元，留空不封顶）" name="maxDiscountYuan"><InputNumber min={0.01} step={1} style={{ width: '100%' }} /></Form.Item>
            </>
          ) : (
            <Form.Item label="满减金额（元）" name="discountYuan" rules={[{ required: true }]}><InputNumber min={0.01} step={1} style={{ width: '100%' }} /></Form.Item>
          )}
          <Form.Item label="发行总量" name="totalQuota" rules={[{ required: true }]}><InputNumber min={1} style={{ width: '100%' }} /></Form.Item>
          <Form.Item label="每人限领" name="perUserLimit" rules={[{ required: true }]}><InputNumber min={1} style={{ width: '100%' }} /></Form.Item>
          <Form.Item label="适用范围" name="scopeType" rules={[{ required: true }]}>
            <Select options={[{ value: 'ALL', label: '全场通用' }, { value: 'PRODUCT', label: '指定商品 SKU' }, { value: 'CATEGORY', label: '指定品类' }]} />
          </Form.Item>
          {scopeTypeWatch === 'PRODUCT' && (
            <Form.Item label="适用商品 SKU" name="scopeIdList" rules={[{ required: true, message: '请选择至少一个适用商品' }]}>
              <Select mode="multiple" showSearch optionFilterProp="label" options={skuOptions} placeholder="选择一个或多个适用商品 SKU" />
            </Form.Item>
          )}
          {scopeTypeWatch === 'CATEGORY' && (
            <Form.Item label="适用品类名称" name="scopeIds" rules={[{ required: true, message: '请输入至少一个品类名称' }]}>
              <Input placeholder="品类名称逗号分隔，如 手机,电脑" />
            </Form.Item>
          )}
          <Form.Item label="有效期" name="timeRange" rules={[{ required: true, message: '请选择有效期' }]}><DatePicker.RangePicker showTime style={{ width: '100%' }} /></Form.Item>
        </Form>
      </Modal>

      <Modal title="新建秒杀活动" open={seckillModalOpen} onCancel={() => setSeckillModalOpen(false)} onOk={submitSeckill} okText="创建" cancelText="取消">
        <Form form={seckillForm} layout="vertical">
          <Form.Item label="活动标题" name="title" rules={[{ required: true, message: '请输入活动标题' }]}><Input placeholder="如 整点爆款秒杀" /></Form.Item>
          <Form.Item label="选择商品 SKU" name="productId" rules={[{ required: true, message: '请选择商品 SKU' }]}>
            <Select showSearch optionFilterProp="label" options={skuOptions} placeholder="选择参与秒杀的商品 SKU" />
          </Form.Item>
          <Form.Item label="秒杀价（元）" name="seckillPriceYuan" rules={[{ required: true, message: '请输入秒杀价' }]}><InputNumber min={0.01} step={0.1} style={{ width: '100%' }} /></Form.Item>
          <Form.Item label="秒杀配额" name="seckillStock" rules={[{ required: true }]}><InputNumber min={1} style={{ width: '100%' }} /></Form.Item>
          <Form.Item label="每人限购" name="perUserLimit" rules={[{ required: true }]}><InputNumber min={1} style={{ width: '100%' }} /></Form.Item>
          <Form.Item label="活动时间" name="timeRange" rules={[{ required: true, message: '请选择活动时间' }]}><DatePicker.RangePicker showTime style={{ width: '100%' }} /></Form.Item>
        </Form>
      </Modal>

      <Modal
        title={`追加秒杀配额：${addStockTarget?.title || ''}`}
        open={Boolean(addStockTarget)}
        onCancel={() => setAddStockTarget(null)}
        onOk={submitAddStock}
        okText="确认追加"
        cancelText="取消"
      >
        <Space direction="vertical" style={{ width: '100%' }}>
          <div>当前剩余配额：{addStockTarget?.availableStock ?? 0} / 总配额：{addStockTarget?.seckillStock ?? 0}（后端将校验不超过物理可用库存并同步刷新 Redis 闸门）</div>
          <InputNumber min={1} precision={0} value={addStockDelta} onChange={setAddStockDelta} style={{ width: '100%' }} placeholder="输入追加件数" />
        </Space>
      </Modal>
    </Card>
  )
}
