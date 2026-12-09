import { useEffect, useMemo, useState } from 'react'
import { Button, Cascader, Empty, Form, Input, Modal, Select, Tag, message } from 'antd'
import { Link } from 'react-router-dom'
import cartApi from '@/api/cart'
import checkoutApi from '@/api/checkout'
import paymentConfigApi from '@/api/paymentConfig'
import addressApi from '@/api/address'
import marketingApi from '@/api/marketing'
import { getRegionTree } from '@/api/region'
import { mallImg, onMallImgError } from '@/assets/mallImgs'
import { clearCheckoutIdempotencyKey, resolveCheckoutIdempotencyKey } from '@/utils/checkoutIdempotency'

const paymentTypeOf = code => {
  if (code === 'STRIPE') return 'Stripe'
  if (code === 'APPLE_PAY') return 'Apple Pay'
  if (code === 'GOOGLE_PAY') return 'Google Pay'
  if (code === 'PAYPAL') return 'PayPal'
  if (code === 'YUNGOUOS_WXPAY') return '云购OS微信'
  if (code === 'YUNGOUOS_ALIPAY') return '云购OS支付宝'
  if (code === 'WXPAY') return '微信'
  if (code === 'ALIPAY') return '支付宝'
  return ''
}
const CHANNEL_META = {
  STRIPE: { name: 'Stripe 在线支付', desc: '跳转 Stripe 安全收银台完成支付（支持银行卡等）', glyph: 'S', cls: 'ali' },
  APPLE_PAY: { name: 'Apple Pay', desc: '通过 Apple Pay 快捷支付（Safari / iOS 设备自动唤起）', glyph: '', cls: 'ali' },
  GOOGLE_PAY: { name: 'Google Pay', desc: '通过 Google Pay 快捷支付（Chrome / Android 设备自动唤起）', glyph: 'G', cls: 'wx' },
  PAYPAL: { name: 'PayPal 支付', desc: '跳转 PayPal 官方收银台完成支付', glyph: 'P', cls: 'ali' },
  YUNGOUOS_WXPAY: { name: '微信支付（YunGouOS·已废弃）', desc: '已废弃渠道，仅保留历史订单兼容', glyph: '微', cls: 'wx' },
  YUNGOUOS_ALIPAY: { name: '支付宝（YunGouOS·已废弃）', desc: '已废弃渠道，仅保留历史订单兼容', glyph: '支', cls: 'ali' },
  WXPAY: { name: '微信支付（直连·已废弃）', desc: '已废弃直连渠道', glyph: '微', cls: 'wx' },
  ALIPAY: { name: '支付宝（直连·已废弃）', desc: '已废弃直连渠道', glyph: '支', cls: 'ali' }
}
const channelMetaOf = code => CHANNEL_META[code] || { name: code, desc: '沙箱演示渠道', glyph: (code || '?').slice(0, 1), cls: '' }

export default function Cart() {
  const [items, setItems] = useState([])
  const [apps, setApps] = useState([])
  const [channelCode, setChannelCode] = useState('')
  const [addressList, setAddressList] = useState([])
  const [selectedAddrId, setSelectedAddrId] = useState(null)
  const [addrOpen, setAddrOpen] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [addrForm] = Form.useForm()
  const [regions, setRegions] = useState([])
  const [myCoupons, setMyCoupons] = useState([])
  const [selectedCouponId, setSelectedCouponId] = useState(null)
  const load = async () => {
    const [cart, payApps, addrs, coupons] = await Promise.all([
      cartApi.list(), paymentConfigApi.listEnabledApps(), addressApi.list(),
      marketingApi.listMyCoupons('UNUSED').catch(() => ({ data: [] }))
    ])
    setItems(cart.data || [])
    setApps(payApps.data || [])
    setMyCoupons(coupons.data || [])
    const list = addrs.data || []
    setAddressList(list)
    if (list.length > 0) {
      const def = list.find(a => a.isDefault === '1') || list[0]
      setSelectedAddrId(def.id)
    } else {
      setSelectedAddrId(null)
    }
  }
  useEffect(() => { load() }, []) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { getRegionTree().then(setRegions).catch(() => {}) }, [])

  const channels = useMemo(() => {
    const seen = new Set(); const list = []
    for (const a of apps) {
      if (!a.channelCode || seen.has(a.channelCode)) continue
      seen.add(a.channelCode)
      list.push({ code: a.channelCode, appId: a.id, ...channelMetaOf(a.channelCode) })
    }
    return list
  }, [apps])
  useEffect(() => {
    if (!channels.some(c => c.code === channelCode)) setChannelCode(channels[0]?.code || '')
  }, [channels]) // eslint-disable-line react-hooks/exhaustive-deps

  const selectedItems = items.filter(i => i.selected)
  const total = selectedItems.reduce((s, i) => s + Number(i.latestPrice || 0) * Number(i.quantity || 0), 0)
  const couponDiscount = useMemo(() => {
    const c = myCoupons.find(x => x.id === selectedCouponId)
    if (!c || total <= 1 || total < (c.minOrderAmount || 0)) return 0
    if (c.couponType === 'DISCOUNT') {
      const rate = c.discountRate || 100
      let d = total - Math.floor((total * rate) / 100)
      if (c.maxDiscountAmount && c.maxDiscountAmount > 0) d = Math.min(d, c.maxDiscountAmount)
      return Math.min(Math.max(0, d), total - 1)
    }
    return Math.min(Math.max(0, c.discountAmount || 0), total - 1)
  }, [myCoupons, selectedCouponId, total])
  const finalTotal = Math.max(0, total - couponDiscount)
  const canCheckout = selectedItems.length > 0 && selectedItems.every(i => i.available) && Boolean(channelCode)
  const changeQty = async (row, q) => { await cartApi.put({ productId: row.productId, quantity: q, selected: row.selected }); await load() }
  const removeItem = async productId => { await cartApi.remove(productId); await load() }

  const checkout = async () => {
    if (submitting) return
    const app = apps.find(a => a.channelCode === channelCode)
    if (!app) return message.error('请选择支付方式')
    const paymentType = paymentTypeOf(channelCode)
    if (!paymentType) return message.error(`暂不支持渠道 ${channelCode}`)
    const payload = { paymentType, paymentAppId: app.id }
    if (selectedAddrId) payload.addressId = selectedAddrId
    if (selectedCouponId && couponDiscount > 0) payload.userCouponId = selectedCouponId
    // 同一结算意图（支付方式/地址/券/商品数量不变）重试复用幂等键；成功后才清理。
    const fingerprint = JSON.stringify({
      payload,
      items: selectedItems.map(i => `${i.productId}:${i.quantity}`)
    })
    const idempotencyKey = resolveCheckoutIdempotencyKey(fingerprint)
    setSubmitting(true)
    try {
      const r = await checkoutApi.create(payload, idempotencyKey)
      clearCheckoutIdempotencyKey()
      message.success(`订单已创建：${r.data?.order?.orderNo}`)
      location.hash = '#/orders'
    } finally {
      setSubmitting(false)
    }
  }

  const submitAddr = async () => {
    const v = await addrForm.validateFields()
    const [province, city, district] = v.region || []
    const payload = {
      receiverName: v.receiverName, receiverPhone: v.receiverPhone, detail: v.detail,
      provinceCode: province || '', cityCode: city || '', districtCode: district || '',
      province: regions.find(p => p.value === province)?.label || province || '',
      city: regions.find(p => p.value === province)?.children?.find(c => c.value === city)?.label || city || '',
      district: regions.find(p => p.value === province)?.children?.find(c => c.value === city)?.children?.find(d => d.value === district)?.label || district || '',
      isDefault: v.isDefault ? '1' : '0'
    }
    const r = await addressApi.create(payload)
    message.success('已新增'); setAddrOpen(false); setAddrSelected(r.data.id); await load()
  }
  const setAddrSelected = (id) => setSelectedAddrId(id)

  return <div className="tb-page">
    <div className="container">
      <h2 className="tb-h2">我的购物车</h2>
      {items.length === 0
        ? <div className="tb-cardbox"><Empty description="购物车还是空的">
          <Link to="/"><Button type="primary">去逛逛</Button></Link>
        </Empty></div>
        : items.map(r => (
        <div className="tb-cart-card" key={r.productId}>
          <label className="tb-cart-check">
            <input type="checkbox" checked={r.selected} aria-label={`选择 ${r.title}`} onChange={async e => { await cartApi.select(r.productId, e.target.checked); await load() }} />
          </label>
          <div className="tb-cart-thumb" style={{ aspectRatio: '1/1' }}>
            <img src={mallImg(r.productId)} alt={r.title} onError={onMallImgError} />
          </div>
          <div className="tb-cart-info">
            <div className="tb-goods-title">
              {r.title}
              {r.specText && <Tag style={{ marginLeft: 8, fontWeight: 400 }}>{r.specText}</Tag>}
            </div>
            <div className="tb-cart-sub">{r.available ? `可售 · 库存 ${r.availableStock}` : '缺货或已下架'}</div>
            <div className="tb-cart-meta">
              <span className="tb-cart-price">¥{((r.latestPrice || 0) / 100).toFixed(2)}</span>
              <span className="tb-cart-del" role="button" tabIndex={0} aria-label={`删除 ${r.title}`}
                onClick={() => removeItem(r.productId)}
                onKeyDown={e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); removeItem(r.productId) } }}>删除</span>
              <div className="tb-cart-qty">
                <button type="button" aria-label="减少数量" disabled={r.quantity <= 1} onClick={() => changeQty(r, r.quantity - 1)}>-</button>
                <span>{r.quantity}</span>
                <button type="button" aria-label="增加数量" disabled={!r.available || r.quantity >= (r.availableStock || 99)} onClick={() => changeQty(r, r.quantity + 1)}>+</button>
              </div>
            </div>
          </div>
        </div>
      ))}
      {items.length > 0 && <div className="tb-receiver">
        <div className="tb-addr-row">
          <div className="tb-addr-label">收货地址</div>
          {addressList.length === 0 ? (
            <div className="tb-addr-empty">暂无地址
              <Button size="small" type="link" onClick={() => { addrForm.resetFields(); addrForm.setFieldsValue({ isDefault: true }); setAddrOpen(true) }}>+ 立即新增</Button>
              <Link to="/addresses" className="tb-addr-link" style={{ fontSize: 12, marginLeft: 8 }}>地址管理</Link>
            </div>
          ) : (
            <div className="tb-addr-list">
              {addressList.map(a => (
                <div key={a.id} className={`tb-addr-item${selectedAddrId === a.id ? ' active' : ''}`} onClick={() => setAddrSelected(a.id)}>
                  <div className="tb-addr-head">
                    <b>{a.receiverName}</b> <span>{a.receiverPhone}</span>
                    {a.isDefault === '1' && <span className="tb-addr-tag">默认</span>}
                  </div>
                  <div className="tb-addr-body">{a.province}{a.city}{a.district}{a.detail}</div>
                </div>
              ))}
              <Button size="small" type="dashed" style={{ height: 56, width: 110 }} onClick={() => { addrForm.resetFields(); addrForm.setFieldsValue({ isDefault: addressList.length === 0 }); setAddrOpen(true) }}>+ 新增</Button>
              <Link to="/addresses" className="tb-addr-link">管理 ›</Link>
            </div>
          )}
        </div>
        <div className="m-pay-label">优惠券（可选）</div>
        <div style={{ marginBottom: 12 }}>
          <Select
            allowClear
            style={{ width: '100%' }}
            placeholder={myCoupons.length > 0 ? '选择可用优惠券' : '暂无可用优惠券，可前往「秒杀券」领取'}
            value={selectedCouponId}
            onChange={(val) => setSelectedCouponId(val || null)}
            options={myCoupons.map(c => {
              const eligible = total >= (c.minOrderAmount || 0)
              return {
                value: c.id,
                disabled: !eligible,
                label: `${c.couponName}${eligible ? '' : `（需满 ¥${((c.minOrderAmount || 0) / 100).toFixed(2)}）`}`
              }
            })}
          />
        </div>
        <div className="m-pay-label">支付方式</div>
        <div className="m-pay-list">
          {channels.map(c => (
            <div key={c.code} className={`m-pay-item${c.code === channelCode ? ' active' : ''}`} onClick={() => setChannelCode(c.code)}>
              <div className={`m-pay-logo ${c.cls}`}>{c.glyph}</div>
              <div className="m-pay-info">
                <div className="m-pay-name">{c.name}</div>
                <div className="m-pay-desc">{c.desc}</div>
              </div>
              <div className="m-pay-check" />
            </div>
          ))}
        </div>
      </div>}
      <div className="tb-cart-bar">
        <span className="m-dim">已选 <b className="m-count">{selectedItems.length}</b> 件商品</span>
        <div className="tb-cart-total">
          合计：<b>¥{(finalTotal / 100).toFixed(2)}</b>
          {couponDiscount > 0 && <span style={{ fontSize: 11, color: '#ff4d4f', marginLeft: 4 }}>（已减 ¥{(couponDiscount / 100).toFixed(2)}）</span>}
        </div>
        <Button className="tb-cart-checkout" disabled={!canCheckout || submitting} loading={submitting} onClick={checkout}>结 算</Button>
      </div>
    </div>
    <Modal open={addrOpen} onCancel={() => setAddrOpen(false)} title="新增收货地址" onOk={submitAddr}>
      <Form form={addrForm} layout="vertical" preserve={false}>
        <Form.Item name="receiverName" label="收货人" rules={[{ required: true, message: '请输入收货人姓名' }]}><Input maxLength={32} /></Form.Item>
        <Form.Item name="receiverPhone" label="电话" rules={[{ required: true, message: '请输入手机号' }, { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确' }]}><Input maxLength={32} /></Form.Item>
        <Form.Item name="region" label="所在地区" rules={[{ required: true, message: '请选择省/市/区' }]}><Cascader options={regions} placeholder="省 / 市 / 区" changeOnSelect /></Form.Item>
        <Form.Item name="detail" label="详细地址" rules={[{ required: true, message: '请输入详细地址' }]}><Input.TextArea maxLength={128} rows={2} placeholder="街道、门牌号等" /></Form.Item>
      </Form>
    </Modal>
  </div>
}
