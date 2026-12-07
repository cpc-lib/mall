import { useCallback, useEffect, useState } from 'react'
import { Alert, Button, Card, Divider, Drawer, Form, Input, InputNumber, message, Modal, Select, Space, Tabs, Table, Tag, Typography } from 'antd'
import paymentConfigApi from '@/api/paymentConfig'
import { CONFIG_STATUS_COLOR } from '@/utils/statusLabels'

const defaultChannelForm = () => ({
  id: null,
  channelName: '',
  channelCode: 'STRIPE',
  channelStatus: 'ENABLED',
  deprecated: '0',
  channelDesc: '',
  configParams: '{"apiBaseUrl":"https://api.stripe.com","currency":"cny","successUrl":"http://localhost:3000/#/orders?stripe_paid=1&orderNo={ORDER_NO}","cancelUrl":"http://localhost:3000/#/orders?stripe_cancel=1&orderNo={ORDER_NO}"}',
  stripeSecretKey: '',
  stripePublishableKey: '',
  stripeWebhookSecret: '',
  paypalClientId: '',
  paypalClientSecret: '',
  paypalWebhookId: '',
  yungouosMchId: '',
  yungouosKey: '',
  sortOrder: 0
})

const defaultAppForm = () => ({
  id: null,
  appName: '',
  appCode: '',
  appStatus: 'ENABLED',
  channelId: null,
  appDesc: '',
  sortOrder: 0
})

export default function PaymentConfig() {
  const [activeTab, setActiveTab] = useState('channel')
  const [channelList, setChannelList] = useState([])
  const [channelLoading, setChannelLoading] = useState(false)
  const [appList, setAppList] = useState([])
  const [appLoading, setAppLoading] = useState(false)
  const [appPage, setAppPage] = useState(1)
  const [appSize, setAppSize] = useState(10)
  const [appTotal, setAppTotal] = useState(0)
  const [channelDialogVisible, setChannelDialogVisible] = useState(false)
  const [appDialogVisible, setAppDialogVisible] = useState(false)
  const [channelForm] = Form.useForm()
  const [appForm] = Form.useForm()
  const [editingChannel, setEditingChannel] = useState(null)
  const [editingApp, setEditingApp] = useState(null)

  const loadChannels = useCallback(() => {
    setChannelLoading(true)
    paymentConfigApi.listAllChannels().then((response) => {
      setChannelList(response?.data || [])
    }).catch(() => { /* 拦截器已提示 */ })
      .finally(() => setChannelLoading(false))
  }, [])

  const loadApps = (p = appPage, s = appSize) => {
    setAppLoading(true)
    paymentConfigApi.listAllApps(p, s).then((response) => {
      const data = response?.data || {}
      setAppList(data.records || [])
      setAppTotal(data.total || 0)
      setAppPage(data.page || p)
      setAppSize(data.size || s)
    }).catch(() => { /* 拦截器已提示 */ })
      .finally(() => setAppLoading(false))
  }

  useEffect(() => {
    loadChannels()
    loadApps(1)
  }, [loadChannels])

  const openChannelDialog = (row) => {
    setEditingChannel(row || null)
    if (row) {
      channelForm.setFieldsValue({ ...row })
    } else {
      channelForm.setFieldsValue(defaultChannelForm())
    }
    setChannelDialogVisible(true)
  }

  const submitChannel = () => {
    channelForm.validateFields().then((values) => {
      if (values.configParams) {
        try {
          JSON.parse(values.configParams)
        } catch {
          message.error('渠道参数JSON格式错误')
          return
        }
      }

      const request = editingChannel
        ? paymentConfigApi.updateChannel(editingChannel.id, values)
        : paymentConfigApi.createChannel(values)

      request.then((response) => {
        message.success(response.message || '保存成功')
        setChannelDialogVisible(false)
        loadChannels()
        loadApps()
      })
    })
  }

  const toggleChannelStatus = (row) => {
    const targetStatus = row.channelStatus === 'ENABLED' ? 'DISABLED' : 'ENABLED'
    paymentConfigApi.updateChannelStatus(row.id, targetStatus).then((response) => {
      message.success(response.message || '状态修改成功')
      loadChannels()
      loadApps()
    })
  }

  const deleteChannel = (row) => {
    Modal.confirm({
      title: '确认删除该支付渠道？',
      content: '若已有应用关联，数据库会拒绝删除。',
      okText: '确认',
      cancelText: '取消',
      onOk: () => {
        paymentConfigApi.deleteChannel(row.id).then((response) => {
          message.success(response.message || '删除成功')
          loadChannels()
          loadApps()
        })
      }
    })
  }

  const openAppDialog = (row) => {
    setEditingApp(row || null)
    if (row) {
      appForm.setFieldsValue({ ...row })
    } else {
      appForm.setFieldsValue(defaultAppForm())
    }
    setAppDialogVisible(true)
  }

  const submitApp = () => {
    appForm.validateFields().then((values) => {
      const request = editingApp
        ? paymentConfigApi.updateApp(editingApp.id, values)
        : paymentConfigApi.createApp(values)

      request.then((response) => {
        message.success(response.message || '保存成功')
        setAppDialogVisible(false)
        loadApps()
      })
    })
  }

  const toggleAppStatus = (row) => {
    const targetStatus = row.appStatus === 'ENABLED' ? 'DISABLED' : 'ENABLED'
    paymentConfigApi.updateAppStatus(row.id, targetStatus).then((response) => {
      message.success(response.message || '状态修改成功')
      loadApps()
    })
  }

  const deleteApp = (row) => {
    Modal.confirm({
      title: '确认删除该支付应用？',
      content: '历史订单仍会保留支付应用ID。',
      okText: '确认',
      cancelText: '取消',
      onOk: () => {
        paymentConfigApi.deleteApp(row.id).then((response) => {
          message.success(response.message || '删除成功')
          loadApps()
        })
      }
    })
  }

  const reloadConfig = () => {
    paymentConfigApi.reload().then((response) => {
      message.success(response.message || '配置重新加载成功')
    })
  }

  const channelColumns = [
    { title: '#', width: 50, render: (_, __, index) => index + 1 },
    { title: '渠道名称', dataIndex: 'channelName', width: 140 },
    { title: '渠道编码', dataIndex: 'channelCode', width: 120 },
    {
      title: '状态',
      dataIndex: 'channelStatus',
      width: 150,
      render: (status, row) => (
        <Space size={4}>
          <Tag color={CONFIG_STATUS_COLOR[status] || 'default'}>{status}</Tag>
          {row.deprecated === '1' && <Tag color="default">已废弃</Tag>}
        </Space>
      )
    },
    { title: '描述', dataIndex: 'channelDesc' },
    { title: '排序', dataIndex: 'sortOrder', width: 80 },
    {
      title: '操作',
      width: 260,
      align: 'center',
      render: (_, row) => (
        <Space size="small">
          <Button type="link" onClick={() => openChannelDialog(row)}>编辑</Button>
          <Button
            type="link"
            disabled={row.deprecated === '1' && row.channelStatus !== 'ENABLED'}
            onClick={() => toggleChannelStatus(row)}
          >
            {row.channelStatus === 'ENABLED' ? '禁用' : '启用'}
          </Button>
          <Button type="link" danger onClick={() => deleteChannel(row)}>删除</Button>
        </Space>
      )
    }
  ]

  const appColumns = [
    { title: '#', width: 50, render: (_, __, index) => index + 1 },
    { title: '应用名称', dataIndex: 'appName', width: 170 },
    { title: '应用编码', dataIndex: 'appCode', width: 190 },
    { title: '所属渠道', dataIndex: 'channelName', width: 120 },
    {
      title: '状态',
      dataIndex: 'appStatus',
      width: 110,
      render: (status) => (
        <Tag color={CONFIG_STATUS_COLOR[status] || 'default'}>{status}</Tag>
      )
    },
    { title: '描述', dataIndex: 'appDesc' },
    { title: '排序', dataIndex: 'sortOrder', width: 80 },
    {
      title: '操作',
      width: 260,
      align: 'center',
      render: (_, row) => (
        <Space size="small">
          <Button type="link" onClick={() => openAppDialog(row)}>编辑</Button>
          <Button type="link" onClick={() => toggleAppStatus(row)}>
            {row.appStatus === 'ENABLED' ? '禁用' : '启用'}
          </Button>
          <Button type="link" danger onClick={() => deleteApp(row)}>删除</Button>
        </Space>
      )
    }
  ]

  return (
    <div>
      <Typography.Title level={4} style={{ marginTop: 0, marginBottom: 16 }}>支付配置</Typography.Title>

      <Card>
        <Tabs
          activeKey={activeTab}
          onChange={setActiveTab}
          type="card"
          items={[
            {
              key: 'channel',
              label: '支付渠道配置',
              children: (
                <>
                  <Space style={{ marginBottom: 16 }}>
                    <Button type="primary" onClick={() => openChannelDialog()}>新增渠道</Button>
                    <Button onClick={loadChannels}>刷新</Button>
                    <Button type="primary" onClick={reloadConfig}>重新加载配置缓存</Button>
                  </Space>
                  <Table
                    rowKey="id"
                    dataSource={channelList}
                    columns={channelColumns}
                    bordered
                    loading={channelLoading}
                    pagination={false}
                  />
                </>
              )
            },
            {
              key: 'app',
              label: '支付应用配置',
              children: (
                <>
                  <Space style={{ marginBottom: 16 }}>
                    <Button type="primary" onClick={() => openAppDialog()}>新增应用</Button>
                    <Button onClick={() => loadApps()}>刷新</Button>
                    <Button type="primary" onClick={reloadConfig}>重新加载配置缓存</Button>
                  </Space>
                  <Table
                    rowKey="id"
                    dataSource={appList}
                    columns={appColumns}
                    bordered
                    loading={appLoading}
                    pagination={{
                      current: appPage,
                      pageSize: appSize,
                      total: appTotal,
                      showSizeChanger: true,
                      pageSizeOptions: [10, 20, 50, 100],
                      showTotal: t => `共 ${t} 条`,
                      onChange: (p, s) => loadApps(p, s)
                    }}
                  />
                </>
              )
            }
          ]}
        />
      </Card>

      <Drawer
        title={editingChannel ? '编辑支付渠道' : '新增支付渠道'}
        open={channelDialogVisible}
        width={560}
        onClose={() => setChannelDialogVisible(false)}
        footer={<div style={{ textAlign: 'right' }}>
          <Button style={{ marginRight: 8 }} onClick={() => setChannelDialogVisible(false)}>取消</Button>
          <Button type="primary" onClick={submitChannel}>保存</Button>
        </div>}
      >
        <Form form={channelForm} layout="vertical">
          <Form.Item label="渠道名称" name="channelName" rules={[{ required: true, message: '请输入渠道名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item label="渠道编码" name="channelCode" rules={[{ required: true, message: '请输入渠道编码' }]}>
            <Input placeholder="例如：STRIPE、APPLE_PAY、GOOGLE_PAY、PAYPAL" />
          </Form.Item>
          <Form.Item label="状态" name="channelStatus" rules={[{ required: true, message: '请选择状态' }]}>
            <Select>
              <Select.Option value="ENABLED">启用</Select.Option>
              <Select.Option value="DISABLED">禁用</Select.Option>
            </Select>
          </Form.Item>
          <Form.Item label="是否已废弃" name="deprecated" initialValue="0">
            <Select>
              <Select.Option value="0">否（正常渠道）</Select.Option>
              <Select.Option value="1">是（已废弃，仅保留历史订单兼容）</Select.Option>
            </Select>
          </Form.Item>
          <Form.Item label="排序" name="sortOrder" initialValue={0}>
            <InputNumber min={0} step={1} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item label="描述" name="channelDesc">
            <Input />
          </Form.Item>
          <Divider plain orientation="left">Stripe / Apple Pay / Google Pay 商户信息（主推）</Divider>
          <Form.Item label="Stripe Secret Key（sk_test_... / sk_live_...）" name="stripeSecretKey">
            <Input.Password autoComplete="new-password" placeholder="Apple Pay / Google Pay 留空将自动复用 STRIPE 渠道密钥；保存后显示为 ******" />
          </Form.Item>
          <Form.Item label="Stripe Publishable Key（pk_test_... / pk_live_...）" name="stripePublishableKey">
            <Input placeholder="在 Stripe Dashboard → Developers → API keys 获取" />
          </Form.Item>
          <Form.Item label="Stripe Webhook Secret（whsec_...）" name="stripeWebhookSecret">
            <Input.Password autoComplete="new-password" placeholder="Webhook 签名密钥，保存后显示为 ******" />
          </Form.Item>
          <Divider plain orientation="left">PayPal 商户信息（主推）</Divider>
          <Form.Item label="PayPal Client ID" name="paypalClientId">
            <Input placeholder="在 PayPal Developer Dashboard 获取 REST App Client ID" />
          </Form.Item>
          <Form.Item label="PayPal Client Secret" name="paypalClientSecret">
            <Input.Password autoComplete="new-password" placeholder="保存后显示为 ******，留空不修改请保持 ******" />
          </Form.Item>
          <Form.Item label="PayPal Webhook ID" name="paypalWebhookId">
            <Input placeholder="PayPal Webhook ID（用于官方验签接口校验异步通知）" />
          </Form.Item>
          <Divider plain orientation="left">YunGouOS 商户信息（已废弃·仅历史兼容）</Divider>
          <Form.Item label="YunGouOS 商户号（mch_id）" name="yungouosMchId">
            <Input placeholder="在 YunGouOS 控制台获取的微信/支付宝商户号" />
          </Form.Item>
          <Form.Item label="YunGouOS 商户密钥（key）" name="yungouosKey">
            <Input.Password autoComplete="new-password" placeholder="保存后显示为 ******，留空不修改请保持 ******" />
          </Form.Item>
          <Divider plain orientation="left">微信直连商户信息（已废弃·仅历史兼容）</Divider>
          <Form.Item label="微信 AppID" name="appid">
            <Input placeholder="例如：wx74862e0dfcf69954" />
          </Form.Item>
          <Form.Item label="微信商户号" name="mchId">
            <Input placeholder="例如：1558950191" />
          </Form.Item>
          <Form.Item label="商户 API 证书序列号" name="mchSerialNo">
            <Input />
          </Form.Item>
          <Form.Item label="商户私钥（apiclient_key.pem 内容）" name="privateKey">
            <Input.Password placeholder={'-----BEGIN PRIVATE KEY-----\n...\n-----END PRIVATE KEY-----'} />
          </Form.Item>
          <Form.Item label="APIv3 密钥" name="apiV3Key">
            <Input.Password autoComplete="new-password" />
          </Form.Item>
          <Form.Item label="APIv2 密钥（partnerKey）" name="partnerKey">
            <Input.Password autoComplete="new-password" />
          </Form.Item>
          <Divider plain orientation="left">支付宝直连商户信息（已废弃·仅历史兼容）</Divider>
          <Form.Item label="支付宝应用 ID" name="alipayAppId">
            <Input placeholder="例如：9021000136667568" />
          </Form.Item>
          <Form.Item label="卖家 PID（seller_id）" name="sellerId">
            <Input />
          </Form.Item>
          <Form.Item label="应用私钥（base64）" name="merchantPrivateKey">
            <Input.Password />
          </Form.Item>
          <Form.Item label="支付宝公钥（base64）" name="alipayPublicKey">
            <Input.TextArea rows={4} />
          </Form.Item>
          <Form.Item label="渠道参数JSON" name="configParams">
            <Input.TextArea rows={8} placeholder='例如：{"domain":"https://api.mch.weixin.qq.com"}' />
          </Form.Item>
        </Form>
      </Drawer>

      <Drawer
        title={editingApp ? '编辑支付应用' : '新增支付应用'}
        open={appDialogVisible}
        width={640}
        onClose={() => setAppDialogVisible(false)}
        footer={<div style={{ textAlign: 'right' }}>
          <Button style={{ marginRight: 8 }} onClick={() => setAppDialogVisible(false)}>取消</Button>
          <Button type="primary" onClick={submitApp}>保存</Button>
        </div>}
      >
        <Form form={appForm} layout="vertical">
          <Form.Item label="应用名称" name="appName" rules={[{ required: true, message: '请输入应用名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item label="应用编码" name="appCode" rules={[{ required: true, message: '请输入应用编码' }]}>
            <Input placeholder="例如：WXPAY_DEFAULT" />
          </Form.Item>
          <Form.Item label="所属渠道" name="channelId" rules={[{ required: true, message: '请选择支付渠道' }]}>
            <Select placeholder="请选择支付渠道">
              {channelList.map((channel) => (
                <Select.Option key={channel.id} value={channel.id}>
                  {channel.channelName}（{channel.channelCode}）
                </Select.Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item label="状态" name="appStatus" rules={[{ required: true, message: '请选择状态' }]}>
            <Select>
              <Select.Option value="ENABLED">启用</Select.Option>
              <Select.Option value="DISABLED">禁用</Select.Option>
            </Select>
          </Form.Item>
          <Form.Item label="排序" name="sortOrder" initialValue={0}>
            <InputNumber min={0} step={1} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item label="描述" name="appDesc">
            <Input />
          </Form.Item>
          <Alert
            type="info"
            showIcon
            message="商户参数（appid/商户号/密钥等）统一在「支付渠道配置」中维护"
            style={{ marginBottom: 8 }}
          />
        </Form>
      </Drawer>
    </div>
  )
}
