import { useEffect, useState } from 'react'
import { Button, Empty, Modal, Progress, Radio, Tabs, Tag, message } from 'antd'
import { useNavigate } from 'react-router-dom'
import marketingApi from '@/api/marketing'
import paymentConfigApi from '@/api/paymentConfig'
import addressApi from '@/api/address'
import { getAccessToken } from '@/utils/authStore'

const fenToYuan = (fen) => `¥${((Number(fen) || 0) / 100).toFixed(2)}`
const paymentTypeOf = (code) => ({
  STRIPE: 'Stripe',
  APPLE_PAY: 'Apple Pay',
  GOOGLE_PAY: 'Google Pay',
  PAYPAL: 'PayPal'
}[code] || '')
const SECKILL_POLL_INTERVAL_MS = 500
const SECKILL_POLL_MAX_ATTEMPTS = 10
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const pollSeckillResult = async (requestId) => {
  for (let attempt = 0; attempt < SECKILL_POLL_MAX_ATTEMPTS; attempt += 1) {
    await sleep(SECKILL_POLL_INTERVAL_MS)
    try {
      const r = await marketingApi.getSeckillOrderResult(requestId)
      const data = r.data || {}
      if (data.status === 'SUCCESS' || data.status === 'FAILED') return data
    } catch (e) {
      // 单次查询失败继续轮询，直到上限
    }
  }
  return null
}

export default function Marketing() {
  const nav = useNavigate()
  const loggedIn = Boolean(getAccessToken())
  const [activities, setActivities] = useState([])
  const [templates, setTemplates] = useState([])
  const [myCoupons, setMyCoupons] = useState([])
  const [apps, setApps] = useState([])
  const [addresses, setAddresses] = useState([])
  const [seckillTarget, setSeckillTarget] = useState(null)
  const [selectedAppId, setSelectedAppId] = useState(null)
  const [selectedAddrId, setSelectedAddrId] = useState(null)
  const [submitting, setSubmitting] = useState(false)

  const loadPublic = () => {
    marketingApi.listSeckillActivities().then((r) => setActivities(r.data || [])).catch(() => {})
    marketingApi.listCouponTemplates().then((r) => setTemplates(r.data || [])).catch(() => {})
    paymentConfigApi.listEnabledApps().then((r) => {
      const list = (r.data || []).filter((a) => Boolean(paymentTypeOf(a.channelCode)))
      setApps(list)
      if (list.length > 0) setSelectedAppId((prev) => prev || list[0].id)
    }).catch(() => {})
  }

  const loadMine = () => {
    if (!getAccessToken()) return
    marketingApi.listMyCoupons().then((r) => setMyCoupons(r.data || [])).catch(() => {})
    addressApi.list().then((r) => {
      const list = r.data || []
      setAddresses(list)
      if (list.length > 0) {
        const def = list.find((a) => a.isDefault === '1') || list[0]
        setSelectedAddrId((prev) => prev || def.id)
      }
    }).catch(() => {})
  }

  useEffect(() => {
    loadPublic()
    loadMine()
  }, [])

  const claim = async (tpl) => {
    if (!loggedIn) {
      message.info('请先登录后再领取优惠券')
      nav('/login')
      return
    }
    await marketingApi.claimCoupon(tpl.id)
    message.success(`已领取「${tpl.name}」`)
    loadPublic()
    loadMine()
  }

  const openSeckill = (act) => {
    if (!loggedIn) {
      message.info('请先登录后再参与秒杀')
      nav('/login')
      return
    }
    setSeckillTarget(act)
  }

  const submitSeckill = async () => {
    if (!seckillTarget || submitting) return
    const app = apps.find((a) => a.id === selectedAppId) || apps[0]
    if (!app) {
      message.error('暂无可用支付方式')
      return
    }
    setSubmitting(true)
    try {
      const r = await marketingApi.placeSeckillOrder(seckillTarget.id, {
        quantity: 1,
        paymentType: paymentTypeOf(app.channelCode),
        paymentAppId: app.id,
        addressId: selectedAddrId || undefined
      })
      const accepted = r.data || {}
      if (accepted.status === 'SUCCESS' && accepted.orderNo) {
        message.success(`秒杀下单成功：${accepted.orderNo}`)
        setSeckillTarget(null)
        nav('/orders')
        return
      }
      if (!accepted.requestId) {
        message.error('秒杀下单失败，请重试')
        return
      }
      const result = await pollSeckillResult(accepted.requestId)
      if (!result) {
        message.info('下单处理中，请稍后到订单列表查看')
        setSeckillTarget(null)
        nav('/orders')
        return
      }
      if (result.status === 'SUCCESS') {
        message.success(`秒杀下单成功：${result.orderNo}`)
        setSeckillTarget(null)
        nav('/orders')
        return
      }
      message.error(result.reason || '秒杀下单失败')
      setSeckillTarget(null)
      loadPublic()
    } catch (e) {
      // 请求拦截器已统一提示错误
    } finally {
      setSubmitting(false)
    }
  }

  const now = Date.now()
  const activityStatus = (a) => {
    if ((a.availableStock || 0) <= 0) return { label: '已抢光', color: 'default', canBuy: false }
    if (a.startTime && now < new Date(a.startTime).getTime()) return { label: '即将开始', color: 'blue', canBuy: false }
    if (a.endTime && now > new Date(a.endTime).getTime()) return { label: '已结束', color: 'default', canBuy: false }
    return { label: '抢购中', color: 'red', canBuy: true }
  }

  return (
    <div className="tb-page">
      <div className="container">
        <h2 className="tb-h2">秒杀与领券中心</h2>
        <div className="tb-cardbox">
          <Tabs
            items={[
              {
                key: 'seckill',
                label: '限时秒杀',
                children: activities.length === 0 ? (
                  <Empty description="暂无进行中的秒杀活动" />
                ) : (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                    {activities.map((a) => {
                      const st = activityStatus(a)
                      const soldPct = a.seckillStock > 0 ? Math.min(100, Math.round(((a.soldCount || 0) / a.seckillStock) * 100)) : 0
                      return (
                        <div key={a.id} style={{ border: '1px solid #f0f0f0', borderRadius: 10, padding: 12, background: '#fff' }}>
                          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                            <strong style={{ fontSize: 15 }}>{a.title}</strong>
                            <Tag color={st.color}>{st.label}</Tag>
                          </div>
                          <div style={{ fontSize: 13, color: '#595959', marginBottom: 6 }}>
                            {a.productTitle}{a.skuSpecText ? ` · ${a.skuSpecText}` : ''}
                          </div>
                          <div style={{ display: 'flex', alignItems: 'baseline', gap: 8, marginBottom: 6 }}>
                            <span style={{ color: '#ff4d4f', fontSize: 18, fontWeight: 700 }}>{fenToYuan(a.seckillPrice)}</span>
                            <span style={{ color: '#999', fontSize: 12, textDecoration: 'line-through' }}>{fenToYuan(a.originalPrice)}</span>
                            <span style={{ marginLeft: 'auto', fontSize: 12, color: '#8c8c8c' }}>剩 {a.availableStock} 件 · 限购 {a.perUserLimit} 件</span>
                          </div>
                          <Progress percent={soldPct} size="small" strokeColor="#ff4d4f" showInfo={false} />
                          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 8 }}>
                            <Button type="primary" danger size="small" disabled={!st.canBuy} onClick={() => openSeckill(a)}>
                              {st.canBuy ? '立即抢购' : st.label}
                            </Button>
                          </div>
                        </div>
                      )
                    })}
                  </div>
                )
              },
              {
                key: 'coupons',
                label: '领券中心',
                children: templates.length === 0 ? (
                  <Empty description="暂无可领取优惠券" />
                ) : (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                    {templates.map((t) => {
                      const left = Math.max(0, (t.totalQuota || 0) - (t.claimedCount || 0))
                      return (
                        <div key={t.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', border: '1px solid #ffd591', background: '#fffbe6', borderRadius: 10, padding: 12 }}>
                          <div>
                            <div style={{ fontWeight: 600, fontSize: 14, color: '#ad4e00' }}>{t.name}</div>
                            <div style={{ fontSize: 12, color: '#8c8c8c', marginTop: 4 }}>
                              {t.couponType === 'DISCOUNT'
                                ? `${(t.discountRate / 10).toFixed(1)} 折${t.minOrderAmount > 0 ? ` · 满 ${fenToYuan(t.minOrderAmount)} 可用` : ''}`
                                : `满 ${fenToYuan(t.minOrderAmount)} 减 ${fenToYuan(t.discountAmount)}`}
                              {' · '}剩余 {left} 张
                            </div>
                          </div>
                          <Button type="primary" size="small" disabled={left <= 0} onClick={() => claim(t)}>
                            {left > 0 ? '领取' : '已领完'}
                          </Button>
                        </div>
                      )
                    })}
                  </div>
                )
              },
              {
                key: 'mine',
                label: `我的优惠券 (${myCoupons.length})`,
                children: !loggedIn ? (
                  <Empty description="登录后查看我的优惠券">
                    <Button type="primary" onClick={() => nav('/login')}>去登录</Button>
                  </Empty>
                ) : myCoupons.length === 0 ? (
                  <Empty description="还没有领取优惠券" />
                ) : (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                    {myCoupons.map((c) => (
                      <div key={c.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', border: '1px solid #f0f0f0', borderRadius: 10, padding: 12 }}>
                        <div>
                          <div style={{ fontWeight: 600 }}>{c.couponName}</div>
                          <div style={{ fontSize: 12, color: '#8c8c8c', marginTop: 4 }}>
                            {c.couponType === 'DISCOUNT'
                              ? `${(c.discountRate / 10).toFixed(1)} 折`
                              : `满 ${fenToYuan(c.minOrderAmount)} 减 ${fenToYuan(c.discountAmount)}`}
                            {' · '}有效期至 {c.expireTime ? new Date(c.expireTime).toLocaleDateString() : '-'}
                          </div>
                        </div>
                        <Tag color={c.status === 'UNUSED' ? 'green' : 'default'}>
                          {c.status === 'UNUSED' ? '可使用' : c.status === 'USED' ? '已使用' : '已过期'}
                        </Tag>
                      </div>
                    ))}
                  </div>
                )
              }
            ]}
          />
        </div>
      </div>

      <Modal
        open={Boolean(seckillTarget)}
        title={seckillTarget ? `秒杀抢购：${seckillTarget.title}` : '秒杀抢购'}
        onCancel={() => setSeckillTarget(null)}
        onOk={submitSeckill}
        confirmLoading={submitting}
        okText="确认抢购下单"
        cancelText="取消"
      >
        {seckillTarget && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div>
              商品：<strong>{seckillTarget.productTitle}</strong> · 秒杀价 <strong style={{ color: '#ff4d4f' }}>{fenToYuan(seckillTarget.seckillPrice)}</strong>
            </div>
            <div>
              <div style={{ marginBottom: 6, fontWeight: 500 }}>选择支付方式</div>
              <Radio.Group value={selectedAppId} onChange={(e) => setSelectedAppId(e.target.value)}>
                {apps.map((a) => (
                  <Radio key={a.id} value={a.id} style={{ display: 'block', marginBottom: 6 }}>
                    {paymentTypeOf(a.channelCode)}（{a.appName}）
                  </Radio>
                ))}
              </Radio.Group>
            </div>
            {addresses.length > 0 && (
              <div>
                <div style={{ marginBottom: 6, fontWeight: 500 }}>选择收货地址</div>
                <Radio.Group value={selectedAddrId} onChange={(e) => setSelectedAddrId(e.target.value)}>
                  {addresses.map((a) => (
                    <Radio key={a.id} value={a.id} style={{ display: 'block', marginBottom: 4 }}>
                      {a.receiverName} {a.receiverPhone} - {a.province}{a.city}{a.detail}
                    </Radio>
                  ))}
                </Radio.Group>
              </div>
            )}
          </div>
        )}
      </Modal>
    </div>
  )
}
