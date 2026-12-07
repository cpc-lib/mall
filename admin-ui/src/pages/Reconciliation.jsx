import { useCallback, useEffect, useState } from 'react'
import {
  Alert,
  Button,
  Card,
  Col,
  DatePicker,
  Form,
  message,
  Modal,
  Row,
  Select,
  Space,
  Statistic,
  Table,
  Tag,
  Tooltip,
  Typography,
  Upload
} from 'antd'
import {
  getDiscrepancyDrilldown,
  getReconcileSummary,
  listDiscrepancies,
  listImports,
  listRecords,
  pullChannelBill,
  reconcileImport,
  resolveDiscrepancy,
  uploadBill
} from '@/api/reconciliation'
import ReconcileSummaryDrawer from '@/components/reconciliation/ReconcileSummaryDrawer'
import BillRecordsDrawer from '@/components/reconciliation/BillRecordsDrawer'
import DiscrepancyListDrawer from '@/components/reconciliation/DiscrepancyListDrawer'
import DiscrepancyDrilldownDrawer from '@/components/reconciliation/DiscrepancyDrilldownDrawer'
import ResolveDiscrepancyModal from '@/components/reconciliation/ResolveDiscrepancyModal'

const IMPORT_STATUS_COLOR = { IMPORTED: 'processing', RECONCILED: 'success', FAILED: 'error' }
const RECORD_TYPE_COLOR = { PAY: 'green', REFUND: 'orange' }
const DISCREPANCY_STATUS_COLOR = { OPEN: 'warning', RESOLVED: 'success' }
const BILL_KIND_COLOR = { ALL: 'geekblue', SUCCESS: 'green', REFUND: 'orange' }
const CHANNEL_OPTIONS = [
  { value: 'STRIPE', label: 'Stripe' },
  { value: 'APPLE_PAY', label: 'Apple Pay (Stripe)' },
  { value: 'GOOGLE_PAY', label: 'Google Pay (Stripe)' },
  { value: 'PAYPAL', label: 'PayPal' },
  { value: 'ALIPAY', label: '支付宝' },
  { value: 'WXPAY', label: '微信支付' }
]
const CHANNEL_LABEL = Object.fromEntries(CHANNEL_OPTIONS.map((c) => [c.value, c.label]))
const CHANNEL_COLOR = {
  STRIPE: 'purple',
  APPLE_PAY: 'geekblue',
  GOOGLE_PAY: 'cyan',
  PAYPAL: 'blue',
  ALIPAY: 'processing',
  WXPAY: 'green'
}

const DISCREPANCY_TYPE_OPTIONS = [
  { value: 'PAY_CHANNEL_ONLY', label: '支付-渠道有本地无' },
  { value: 'PAY_LOCAL_ONLY', label: '支付-本地有渠道无' },
  { value: 'PAY_AMOUNT_MISMATCH', label: '支付-金额不一致' },
  { value: 'PAY_STATUS_MISMATCH', label: '支付-状态不一致' },
  { value: 'PAY_SERIAL_MISMATCH', label: '支付-渠道流水号不一致' },
  { value: 'PAY_BIZ_NO_MISMATCH', label: '支付-业务单号不一致' },
  { value: 'PAY_CHANNEL_DUPLICATE', label: '支付-渠道流水重复' },
  { value: 'PAY_LOCAL_DUPLICATE', label: '支付-平台流水重复' },
  { value: 'REFUND_CHANNEL_ONLY', label: '退款-渠道有本地无' },
  { value: 'REFUND_LOCAL_ONLY', label: '退款-本地有渠道无' },
  { value: 'REFUND_AMOUNT_MISMATCH', label: '退款-金额不一致' },
  { value: 'REFUND_STATUS_MISMATCH', label: '退款-状态不一致' },
  { value: 'REFUND_CHANNEL_DUPLICATE', label: '退款-渠道流水重复' }
]

const fen = (v) => (v === null || v === undefined ? '-' : `¥${(v / 100).toFixed(2)}`)

export default function Reconciliation() {
  const [queryDate, setQueryDate] = useState(null)
  const [importList, setImportList] = useState([])
  const [loading, setLoading] = useState(false)
  const [importPage, setImportPage] = useState(1)
  const [importSize, setImportSize] = useState(10)
  const [importTotal, setImportTotal] = useState(0)

  const [uploadDate, setUploadDate] = useState(null)
  const [fileList, setFileList] = useState([])
  const [uploading, setUploading] = useState(false)

  const [pullChannel, setPullChannel] = useState('STRIPE')
  const [pullDate, setPullDate] = useState(null)
  const [pulling, setPulling] = useState(false)

  const [summaryOpen, setSummaryOpen] = useState(false)
  const [summaryLoading, setSummaryLoading] = useState(false)
  const [summary, setSummary] = useState(null)

  const [recordModalOpen, setRecordModalOpen] = useState(false)
  const [currentImport, setCurrentImport] = useState(null)
  const [recordList, setRecordList] = useState([])
  const [recordLoading, setRecordLoading] = useState(false)
  const [recordType, setRecordType] = useState('')
  const [recordPage, setRecordPage] = useState(1)
  const [recordSize, setRecordSize] = useState(10)
  const [recordTotal, setRecordTotal] = useState(0)

  const [discModalOpen, setDiscModalOpen] = useState(false)
  const [discList, setDiscList] = useState([])
  const [discLoading, setDiscLoading] = useState(false)
  const [discStatus, setDiscStatus] = useState('')
  const [discType, setDiscType] = useState('')
  const [discPage, setDiscPage] = useState(1)
  const [discSize, setDiscSize] = useState(10)
  const [discTotal, setDiscTotal] = useState(0)

  const [drillOpen, setDrillOpen] = useState(false)
  const [drillLoading, setDrillLoading] = useState(false)
  const [drillData, setDrillData] = useState(null)

  const [resolveOpen, setResolveOpen] = useState(false)
  const [currentDisc, setCurrentDisc] = useState(null)
  const [resolving, setResolving] = useState(false)

  const loadImports = useCallback(() => {
    setLoading(true)
    const params = { page: importPage, size: importSize }
    if (queryDate) {
      params.billDate = queryDate.format('YYYY-MM-DD')
    }
    listImports(params)
      .then((res) => {
        const data = res?.data || {}
        setImportList(data.records || [])
        setImportTotal(data.total || 0)
      })
      .finally(() => {
        setLoading(false)
      })
  }, [queryDate, importPage, importSize])

  useEffect(() => {
    loadImports()
  }, [loadImports])

  const handleUpload = () => {
    if (!uploadDate) {
      message.warning('请选择账单日期')
      return
    }
    if (!fileList || fileList.length === 0) {
      message.warning('请选择微信交易账单 XLSX 文件')
      return
    }
    const formData = new FormData()
    formData.append('file', fileList[0].originFileObj || fileList[0])
    formData.append('billDate', uploadDate.format('YYYY-MM-DD'))
    formData.append('billType', 'tradebill')
    setUploading(true)
    uploadBill(formData)
      .then((res) => {
        const data = res?.data
        if (data?.status === 'FAILED') {
          message.warning(`对账失败：${data.errorMessage || '未知原因'}`)
        } else if (data?.discrepancyCount > 0) {
          message.success(`上传成功，发现 ${data.discrepancyCount} 笔差异，请查看差异列表`)
        } else {
          message.success(res?.message || '上传并对账完成，无差异')
        }
        setFileList([])
        loadImports()
      })
      .finally(() => {
        setUploading(false)
      })
  }

  const openSummary = (row) => {
    setCurrentImport(row)
    setSummaryOpen(true)
    setSummaryLoading(true)
    getReconcileSummary(row.importNo)
      .then((res) => setSummary(res?.data || null))
      .finally(() => setSummaryLoading(false))
  }

  const openRecords = (row) => {
    setCurrentImport(row)
    setRecordType('')
    setRecordPage(1)
    setRecordModalOpen(true)
  }

  const loadRecords = useCallback(() => {
    if (!currentImport) return
    setRecordLoading(true)
    const params = { page: recordPage, size: recordSize }
    if (recordType) {
      params.recordType = recordType
    }
    listRecords(currentImport.importNo, params)
      .then((res) => {
        const data = res?.data || {}
        setRecordList(data.records || [])
        setRecordTotal(data.total || 0)
      })
      .finally(() => {
        setRecordLoading(false)
      })
  }, [currentImport, recordType, recordPage, recordSize])

  useEffect(() => {
    if (recordModalOpen) {
      loadRecords()
    }
  }, [recordModalOpen, loadRecords])

  const openDisc = (row) => {
    setCurrentImport(row)
    setDiscStatus('')
    setDiscType('')
    setDiscPage(1)
    setDiscModalOpen(true)
  }

  const loadDisc = useCallback(() => {
    if (!currentImport) return
    setDiscLoading(true)
    const params = { page: discPage, size: discSize }
    if (discStatus) {
      params.status = discStatus
    }
    if (discType) {
      params.discrepancyType = discType
    }
    listDiscrepancies(currentImport.importNo, params)
      .then((res) => {
        const data = res?.data || {}
        setDiscList(data.records || [])
        setDiscTotal(data.total || 0)
      })
      .finally(() => {
        setDiscLoading(false)
      })
  }, [currentImport, discStatus, discType, discPage, discSize])

  useEffect(() => {
    if (discModalOpen) {
      loadDisc()
    }
  }, [discModalOpen, loadDisc])

  const handleReconcile = (row) => {
    Modal.confirm({
      title: '确认重新对账',
      content: `确定要对批次 ${row.importNo}（账单日期 ${row.billDate}）重新执行对账吗？已对账批次将直接返回现有结果。`,
      okText: '确认',
      cancelText: '取消',
      onOk: () =>
        reconcileImport(row.importNo).then((res) => {
          message.success(res?.message || '对账完成')
          loadImports()
        })
    })
  }

  const handlePull = () => {
    if (!pullChannel) {
      message.warning('请选择支付渠道')
      return
    }
    if (!pullDate) {
      message.warning('请选择要拉取的对账日期')
      return
    }
    setPulling(true)
    pullChannelBill(pullChannel, pullDate.format('YYYY-MM-DD'))
      .then((res) => {
        message.success(res?.message || '渠道账单拉取并对账完成')
        setImportPage(1)
        loadImports()
      })
      .finally(() => {
        setPulling(false)
      })
  }

  const openDrilldown = (row) => {
    setCurrentDisc(row)
    setDrillData(null)
    setDrillOpen(true)
    setDrillLoading(true)
    getDiscrepancyDrilldown(row.id)
      .then((res) => setDrillData(res?.data || null))
      .finally(() => setDrillLoading(false))
  }

  const openResolve = (row) => {
    setCurrentDisc(row)
    setResolveOpen(true)
  }

  const handleResolve = (remark) => {
    if (!remark.trim()) {
      message.warning('请填写处理备注')
      return
    }
    setResolving(true)
    resolveDiscrepancy(currentDisc.id, remark.trim())
      .then(() => {
        message.success('差异单已标记处理')
        setResolveOpen(false)
        loadDisc()
        loadImports()
      })
      .finally(() => {
        setResolving(false)
      })
  }

  const stats = {
    total: importTotal,
    reconciled: importList.filter((i) => i.status === 'RECONCILED').length,
    failed: importList.filter((i) => i.status === 'FAILED').length,
    discrepancies: importList.reduce((s, i) => s + (i.discrepancyCount || 0), 0)
  }

  const summaryRows = summary ? [
    {
      key: 'PAY', subject: '支付成功',
      channelCount: summary.channelPayCount, localCount: summary.localPayCount,
      channelAmount: summary.channelPayAmount, localAmount: summary.localPayAmount
    },
    {
      key: 'REFUND', subject: '退款成功',
      channelCount: summary.channelRefundCount, localCount: summary.localRefundCount,
      channelAmount: summary.channelRefundAmount, localAmount: summary.localRefundAmount
    },
    {
      key: 'NET', subject: '净额（支付-退款）',
      channelCount: '-', localCount: '-',
      channelAmount: summary.channelNetAmount, localAmount: summary.localNetAmount
    }
  ] : []

  const summaryColumns = [
    { title: '核对科目', dataIndex: 'subject', width: 180 },
    { title: '渠道笔数', dataIndex: 'channelCount', width: 110, align: 'right' },
    { title: '平台笔数', dataIndex: 'localCount', width: 110, align: 'right' },
    { title: '渠道金额', dataIndex: 'channelAmount', width: 140, align: 'right', render: fen },
    { title: '平台金额', dataIndex: 'localAmount', width: 140, align: 'right', render: fen },
    {
      title: '金额差（渠道-平台）', width: 170, align: 'right',
      render: (_, row) => fen(Number(row.channelAmount || 0) - Number(row.localAmount || 0))
    }
  ]

  const importColumns = [
    { title: '批次号', dataIndex: 'importNo', width: 180 },
    {
      title: '支付渠道',
      dataIndex: 'channelCode',
      width: 130,
      render: (code) => <Tag color={CHANNEL_COLOR[code] || 'default'}>{CHANNEL_LABEL[code] || code || 'WXPAY'}</Tag>
    },
    { title: '账单日期', dataIndex: 'billDate', width: 110 },
    {
      title: '账单种类',
      dataIndex: 'billKind',
      width: 110,
      render: (kind, row) => (
        <Tag color={BILL_KIND_COLOR[kind] || 'default'}>{row.billKindText || kind}</Tag>
      )
    },
    {
      title: '文件名',
      dataIndex: 'fileName',
      width: 200,
      ellipsis: true,
      render: (v) => (
        <Tooltip title={v}>
          <span>{v}</span>
        </Tooltip>
      )
    },
    { title: '支付笔数', dataIndex: 'payRecordCount', width: 90, align: 'center' },
    { title: '退款笔数', dataIndex: 'refundRecordCount', width: 90, align: 'center' },
    { title: '坏行', dataIndex: 'badLineCount', width: 70, align: 'center' },
    { title: '已匹配', dataIndex: 'matchedCount', width: 80, align: 'center' },
    {
      title: '差异数',
      dataIndex: 'discrepancyCount',
      width: 80,
      align: 'center',
      render: (v) => (v > 0 ? <Tag color="red">{v}</Tag> : <Tag color="green">0</Tag>)
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (status, row) => (
        <Tooltip title={status === 'FAILED' ? row.errorMessage : ''}>
          <Tag color={IMPORT_STATUS_COLOR[status] || 'default'}>{row.statusText || status}</Tag>
        </Tooltip>
      )
    },
    { title: '导入时间', dataIndex: 'createTime', width: 170 },
    {
      title: '操作',
      width: 300,
      align: 'center',
      fixed: 'right',
      render: (_, row) => (
        <Space size="small" wrap>
          <Button type="link" size="small" onClick={() => openSummary(row)}>
            账账汇总
          </Button>
          <Button type="link" size="small" onClick={() => openRecords(row)}>
            账单流水
          </Button>
          <Button type="link" size="small" onClick={() => openDisc(row)}>
            差异列表
          </Button>
          <Button type="link" size="small" onClick={() => handleReconcile(row)}>
            重新对账
          </Button>
        </Space>
      )
    }
  ]

  const recordColumns = [
    {
      title: '类型',
      dataIndex: 'recordType',
      width: 90,
      render: (t, row) => <Tag color={RECORD_TYPE_COLOR[t] || 'default'}>{row.recordTypeText || t}</Tag>
    },
    { title: '业务单号', dataIndex: 'bizNo', width: 200 },
    { title: '渠道流水号', dataIndex: 'channelSerialNo', width: 220 },
    { title: '交易类型', dataIndex: 'tradeType', width: 120 },
    { title: '交易状态', dataIndex: 'tradeStatus', width: 110 },
    {
      title: '支付金额',
      dataIndex: 'totalAmount',
      width: 110,
      render: (v, row) => (row.recordType === 'PAY' ? fen(v) : '-')
    },
    {
      title: '退款金额',
      dataIndex: 'refundAmount',
      width: 110,
      render: (v, row) => (row.recordType === 'REFUND' ? fen(v) : '-')
    },
    {
      title: '交易/退款时间',
      width: 170,
      render: (_, row) => row.recordType === 'REFUND'
        ? row.refundSuccessTime || row.refundApplyTime || row.tradeTime || '-'
        : row.tradeTime || '-'
    }
  ]

  const discColumns = [
    {
      title: '差异类型',
      dataIndex: 'discrepancyType',
      width: 170,
      render: (t, row) => <Tag color="red">{row.discrepancyTypeText || t}</Tag>
    },
    {
      title: '业务类型',
      dataIndex: 'bizType',
      width: 90,
      render: (t, row) => <Tag color={RECORD_TYPE_COLOR[t] || 'default'}>{row.bizTypeText || t}</Tag>
    },
    { title: '渠道业务单号', dataIndex: 'bizNo', width: 190 },
    { title: '渠道流水号', dataIndex: 'channelSerialNo', width: 190 },
    { title: '平台业务单号', dataIndex: 'localBizNo', width: 190, render: (v) => v || '-' },
    { title: '平台账本单号', dataIndex: 'localLedgerNo', width: 190, render: (v) => v || '-' },
    { title: '平台渠道流水', dataIndex: 'localSerialNo', width: 190, render: (v) => v || '-' },
    { title: '渠道金额', dataIndex: 'channelAmount', width: 110, render: fen },
    { title: '本地金额', dataIndex: 'localAmount', width: 110, render: fen },
    { title: '渠道状态', dataIndex: 'channelStatus', width: 110, render: (v) => v || '-' },
    { title: '本地状态', dataIndex: 'localStatus', width: 110, render: (v) => v || '-' },
    {
      title: '处理状态',
      dataIndex: 'status',
      width: 100,
      render: (s, row) => <Tag color={DISCREPANCY_STATUS_COLOR[s] || 'default'}>{row.statusText || s}</Tag>
    },
    { title: '处理备注', dataIndex: 'resolveRemark', width: 160, ellipsis: true, render: (v) => v || '-' },
    { title: '处理人', dataIndex: 'resolvedBy', width: 100, render: (v) => v || '-' },
    { title: '处理时间', dataIndex: 'resolvedTime', width: 170, render: (v) => v || '-' },
    {
      title: '操作',
      width: 160,
      align: 'center',
      fixed: 'right',
      render: (_, row) => (
        <Space size="small">
          <Button type="link" size="small" onClick={() => openDrilldown(row)}>
            核验下钻
          </Button>
          {row.status === 'OPEN' ? (
            <Button type="link" size="small" onClick={() => openResolve(row)}>
              标记处理
            </Button>
          ) : null}
        </Space>
      )
    }
  ]

  const verificationColumns = [
    { title: '核验字段', dataIndex: 'field', width: 130 },
    { title: '渠道账', dataIndex: 'channelValue', render: (v) => v || '-' },
    { title: '平台账', dataIndex: 'localValue', render: (v) => v || '-' },
    {
      title: '核验结果', dataIndex: 'matched', width: 120, align: 'center',
      render: (matched) => matched === true
        ? <Tag color="green">一致</Tag>
        : matched === false
          ? <Tag color="red">不一致</Tag>
          : <Tag>无法直接核验</Tag>
    }
  ]

  const localLedgerColumns = [
    { title: '账本类型', dataIndex: 'ledgerType', width: 90 },
    { title: '平台账本单号', dataIndex: 'ledgerNo', width: 190 },
    { title: '业务单号', dataIndex: 'bizNo', width: 190 },
    { title: '关联订单号', dataIndex: 'orderNo', width: 190 },
    { title: '支付渠道', dataIndex: 'channel', width: 100, render: (v) => v || '-' },
    { title: '平台渠道流水', dataIndex: 'channelSerialNo', width: 190, render: (v) => v || '-' },
    { title: '金额', dataIndex: 'amount', width: 110, render: fen },
    { title: '状态', dataIndex: 'status', width: 110 },
    { title: '成功时间', dataIndex: 'occurredTime', width: 170, render: (v) => v || '-' },
    { title: '来源支付单', dataIndex: 'sourcePaymentNo', width: 190, render: (v) => v || '-' }
  ]

  return (
    <div>
      <Typography.Title level={4} style={{ marginTop: 0, marginBottom: 16 }}>账账核对</Typography.Title>

        <Card style={{ marginBottom: 16 }}>
          <Alert
            type="info"
            showIcon
            style={{ marginBottom: 16 }}
            message="渠道账 vs 平台交易账：逐笔核对 + 双向扫描 + 总账平衡"
            description="渠道账来自微信交易账单；平台账以 t_payment_order 和 t_refund_order 为权威。支付优先按微信订单号与平台 channelOrderNo 逐笔匹配，订单号只作辅助，避免 1:N 支付尝试被折叠；退款按商户退款单号核对。日切按支付成功时间/退款成功时间统计，并同时核对支付总额、退款总额和净额。"
          />
          <Space wrap size="large">
            <Form layout="inline">
              <Form.Item label="账单日期" required>
                <DatePicker
                  value={uploadDate}
                  onChange={(d) => setUploadDate(d)}
                  disabledDate={(current) => current && current.isAfter(new Date(), 'day')}
                  allowClear={false}
                />
              </Form.Item>
              <Form.Item label="账单文件" required>
                <Upload
                  accept=".xlsx"
                  maxCount={1}
                  fileList={fileList}
                  beforeUpload={(file) => {
                    if (!file.name?.toLowerCase().endsWith('.xlsx')) {
                      message.error('仅支持微信交易账单 XLSX 文件（.xlsx）')
                      return Upload.LIST_IGNORE
                    }
                    return false
                  }}
                  onRemove={() => setFileList([])}
                  onChange={({ fileList: list }) => setFileList(list.slice(-1))}
                >
                  <Button>选择 XLSX 文件</Button>
                </Upload>
              </Form.Item>
              <Form.Item>
                <Button type="primary" loading={uploading} onClick={handleUpload}>
                  上传并对账
                </Button>
              </Form.Item>
            </Form>
          </Space>
        </Card>

        <Card title="多渠道 API 主动拉单对账（Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信）" style={{ marginBottom: 16 }}>
          <Space direction="vertical" style={{ width: '100%' }} size="middle">
            <Alert
              type="info"
              showIcon
              message="直接从所选支付渠道拉取指定自然日（Asia/Shanghai 00:00~24:00）的支付与退款交易记录，自动落入渠道账本并与平台账本双向逐笔核对。"
            />
            <Form layout="inline">
              <Form.Item label="支付渠道" required>
                <Select
                  value={pullChannel}
                  onChange={setPullChannel}
                  options={CHANNEL_OPTIONS}
                  style={{ width: 180 }}
                />
              </Form.Item>
              <Form.Item label="对账日期" required>
                <DatePicker
                  value={pullDate}
                  onChange={setPullDate}
                  placeholder="选择对账日期"
                />
              </Form.Item>
              <Form.Item>
                <Button type="primary" loading={pulling} onClick={handlePull}>
                  从渠道拉取并对账
                </Button>
              </Form.Item>
            </Form>
          </Space>
        </Card>

        <Row gutter={16} style={{ marginBottom: 16 }}>
          <Col span={6}>
            <Card>
              <Statistic title="导入批次总数" value={stats.total} />
            </Card>
          </Col>
          <Col span={6}>
            <Card>
              <Statistic title="本页已对账批次" value={stats.reconciled} valueStyle={{ color: '#3f8600' }} />
            </Card>
          </Col>
          <Col span={6}>
            <Card>
              <Statistic title="本页对账失败批次" value={stats.failed} valueStyle={{ color: '#cf1322' }} />
            </Card>
          </Col>
          <Col span={6}>
            <Card>
              <Statistic title="本页差异数" value={stats.discrepancies} valueStyle={{ color: '#fa8c16' }} />
            </Card>
          </Col>
        </Row>

        <Card style={{ marginBottom: 16 }}>
          <Space style={{ marginBottom: 16 }}>
            <span>账单日期：</span>
            <DatePicker
              value={queryDate}
              onChange={(d) => { setQueryDate(d); setImportPage(1) }}
              allowClear
              placeholder="按账单日期筛选"
            />
            <Button
              type="primary"
              onClick={() => {
                loadImports()
              }}
            >
              查询
            </Button>
            <Button
              onClick={() => {
                setQueryDate(null)
                setImportPage(1)
              }}
            >
              重置
            </Button>
          </Space>
          <Table
            rowKey="id"
            dataSource={importList}
            columns={importColumns}
            bordered
            loading={loading}
            scroll={{ x: 1500 }}
            size="middle"
            pagination={{
              current: importPage,
              pageSize: importSize,
              total: importTotal,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50, 100],
              showTotal: (total) => `共 ${total} 条`,
              onChange: (nextPage, nextSize) => { setImportPage(nextPage); setImportSize(nextSize) }
            }}
          />
        </Card>

      <ReconcileSummaryDrawer
        open={summaryOpen}
        onClose={() => setSummaryOpen(false)}
        currentImport={currentImport}
        loading={summaryLoading}
        summary={summary}
        rows={summaryRows}
        columns={summaryColumns}
        fen={fen}
      />

      <BillRecordsDrawer
        open={recordModalOpen}
        onClose={() => setRecordModalOpen(false)}
        currentImport={currentImport}
        recordType={recordType}
        onRecordTypeChange={(val) => { setRecordType(val || ''); setRecordPage(1) }}
        list={recordList}
        loading={recordLoading}
        columns={recordColumns}
        page={recordPage}
        size={recordSize}
        total={recordTotal}
        onPageChange={(nextPage, nextSize) => { setRecordPage(nextPage); setRecordSize(nextSize) }}
      />

      <DiscrepancyListDrawer
        open={discModalOpen}
        onClose={() => setDiscModalOpen(false)}
        currentImport={currentImport}
        status={discStatus}
        type={discType}
        onStatusChange={(val) => { setDiscStatus(val || ''); setDiscPage(1) }}
        onTypeChange={(val) => { setDiscType(val || ''); setDiscPage(1) }}
        typeOptions={DISCREPANCY_TYPE_OPTIONS}
        list={discList}
        loading={discLoading}
        columns={discColumns}
        page={discPage}
        size={discSize}
        total={discTotal}
        onPageChange={(nextPage, nextSize) => { setDiscPage(nextPage); setDiscSize(nextSize) }}
      />

      <DiscrepancyDrilldownDrawer
        open={drillOpen}
        onClose={() => setDrillOpen(false)}
        currentDisc={currentDisc}
        loading={drillLoading}
        drillData={drillData}
        verificationColumns={verificationColumns}
        recordColumns={recordColumns}
        localLedgerColumns={localLedgerColumns}
      />

      <ResolveDiscrepancyModal
        open={resolveOpen}
        discrepancy={currentDisc}
        confirmLoading={resolving}
        onClose={() => setResolveOpen(false)}
        onSubmit={handleResolve}
      />
    </div>
  )
}
