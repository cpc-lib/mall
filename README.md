# 电商商城平台

> 一个围绕真实交易链路设计的前后端分离商城项目，覆盖商品、购物车、订单、库存、微信/支付宝支付、履约、退款、账单对账、用户与后台管理，并以 DDD、CAS、分布式锁、Transactional Outbox、RabbitMQ Failure DLQ / Parking Lot 等机制保证并发与最终一致性。

## 1. 项目概览

项目由 3 个工程组成：

- `backend/`：Spring Boot 3.5.16 + Java 21 后端。
- `user-ui/`：React 18 用户商城，开发端口 `3000`；仅面向手机端适配，宽屏浏览器中保持最大 480px 的手机画布，不提供桌面版布局。
- `admin-ui/`：React 18 管理后台，开发端口 `3002`。

服务治理使用 Nacos 做服务注册与配置中心；进程间内部调用统一走 Spring Cloud OpenFeign（直连地址可覆盖），网关按 `lb://` 服务名路由。

后端按 8 个限界上下文组织：

```text
shared / product / order / payment / refund / user / cart / bill
```

每个业务上下文采用统一四层：

```text
interfaces → application → domain ← infrastructure
```

完整架构和代码导览见 [15. 代码导览](#15-代码导览)。开发规范见 [AGENTS.md](AGENTS.md)。

## 2. 业务能力

### 2.1 用户商城

- 用户注册、登录、退出、Access/Refresh 双 Token 刷新。
- 会话治理：一次登录一个会话（`sid`），支持按设备查看、踢单设备、踢全部；退出只下线当前设备。
- 登录失败保护：同一用户名连续输错密码达到阈值后短时锁定。
- 商品列表（SPU 服务端分页、关键字搜索、单规格/多规格价格区间展示）、商品详情与参数/销售规格选择、SKU 库存展示。
- 购物车（DM8 `t_cart_item`，由购物车服务统一持久化，展示所选 SKU 规格摘要与双层可售校验）。
- 收货地址 CRUD、默认地址、三级行政区划级联。
- 多商品结算、订单快照价、订单查询；订单列表与详情展示优惠券名称和抵扣金额。
- 优惠券领取与到期前全站站内消息提醒：持久化消息、未读角标、最近消息列表和已读跳转。
- Stripe / Apple Pay / Google Pay 在线支付（主推）：支持 `STRIPE`、`APPLE_PAY`、`GOOGLE_PAY` 经 Stripe Checkout Session 托管收银台下单（`/api/checkout/orders/{orderNo}/stripe-pay`）、`Stripe-Signature` HMAC-SHA256 Webhook 异步回调（支付 `/api/stripe-pay/webhook`、退款 `/api/stripe-pay/refund/webhook`）、主动查单、超时过期关单与渠道退款（Apple Pay / Google Pay 可自动复用主 `STRIPE` 渠道密钥）。
- PayPal 在线支付（主推）：原生对接 PayPal REST API v2（Orders v2 下单与自动 Capture `/api/checkout/orders/{orderNo}/paypal-pay`、官方验签 Webhook 支付 `/api/paypal-pay/webhook` 与退款 `/api/paypal-pay/refund/webhook`、主动查单与 Captures v2 退款）。
- YunGouOS 聚合支付（已标记废弃 `@Deprecated`，代码与历史订单兼容保留）：支持 `YUNGOUOS_WXPAY`（微信扫码）与 `YUNGOUOS_ALIPAY`（支付宝扫码）的 Native 下单、MD5 异步回调验签、主动查单、超时关单、退款与退款状态同步。
- 微信支付 V3 Native 扫码支付、JSAPI 能力、回调、主动查单、退款、账单相关接口（已标记废弃 `@Deprecated`，代码保留以兼容历史订单）。
- 微信支付 V2 Native 兼容链路。
- 支付宝支付、通知、查单、关单、退款、账单下载地址。
- 发货/物流状态查看、送达后手动确认收货，以及送达超时自动确认收货。
- 已付款未发货取消订单。
- 分项退款、仅退款、退货退款、退款申请编辑/撤销；已发货未收货退款由管理员确认商品丢失或已全部回收后再发起渠道退款。
- 支付成功页和退款申请列表（服务端分页）。

### 2.2 管理后台

- 经营驾驶舱（默认首页 `/admin/dashboard`）：聚合净收入、成交率/退单率/坏单率、按 `(渠道, 币种)` 收入构成、待发货订单/待审退款/不平账批次快捷待办，以及一键触发全渠道昨日对账与 CQRS 日宽表刷新入口。
- 订单列表（服务端分页）、订单详情、状态筛选。
- 销售统计：收入统计总览（成交总额、累计退款、净收入、客单价）、月销售额趋势（柱状图/明细表）、支付渠道×币种收入构成、商品维度的成交率/退单率/坏单率/销售额分页排行，以及 CQRS 日聚合宽表（`t_sales_daily_stat` / `t_product_sales_daily_stat`）定时/手动刷新（`POST /api/admin/order/stats/refresh-daily`）。
- 秒杀与优惠券管理：优惠券模板（满减/折扣/限领/发行总量/适用范围 `ALL`/`PRODUCT`/`CATEGORY`）与限时秒杀活动（秒杀价/配额不超物理可用库存/动态追加配额 `POST /api/admin/seckill/{id}/add-stock`/限购/时间窗）的创建与启停管理；秒杀抢购采用 Redis Lua 原子预扣后 MQ 异步建单，前端轮询结果。
- 待发货订单（服务端分页）、模拟发货。
- 强制关单、渠道查单、标记线下已付款。
- 支付尝试记录查看（订单详情内按需加载）。
- 商品 SPU（基础展示属性、销售规格组与多规格 SKU 矩阵）与 SKU 四桶库存管理、上下架、单个/批量库存调整，均支持服务端分页。
- 库存流水分页与审计。
- Excel 库存导入、编辑、确认入库。
- Excel 文件支持本地磁盘或 MinIO 存储。
- 退款申请列表（服务端分页）、受理、拒绝、已发货商品去向判定（丢失/全部回收）、退货签收、渠道重试、状态同步、差价退款。
- 用户列表、启用/禁用、用户详情。
- 密码重置申请列表（服务端分页，待处理优先）、受理/拒绝、管理员直接重置密码。
- 支付渠道和支付应用配置维护（应用列表服务端分页）、缓存刷新。
- 多渠道对账管理：支持从 Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信支付主动 API 拉取交易流水并自动双向逐笔核对，支持 T+1 凌晨定时自动批量拉账对账（`mall.reconcile.auto-pull.enabled=true`）、手动一键触发（`POST /api/reconciliation/bill/auto-run`）与不平账 Webhook 告警（`mall.reconcile.alert.webhook-url`），同时保留微信交易账单 XLSX 上传对账、差异查看、重跑与人工标记处理。
- 资金/结算账核对：`t_payout` 登记渠道结算净额与手续费，`t_payout_reconcile_discrepancy` 记录“实际结算净额 - 交易账预期净额（含手续费）”差异，与交易账账账核对严格分离；管理端对账页提供“结算账”抽屉汇总、Payout 登记与差异查看。
- 账单多币种：渠道拉单为每条流水携带真实币种（Stripe 按渠道配置、PayPal 默认 `USD`、支付宝/微信 `CNY`），同一批次出现多币种直接拒绝核对，汇总返回批次币种，避免跨币种金额直接相加。
- 网关热点营销防护：秒杀下单与领券通过 Redis Lua 令牌桶按 IP、登录用户（本地校验 Access Token 签名解析 `uid`）与活动/资源（`/api/seckill/{id}/order`、`/api/coupons/{id}/claim`）三维限流，多网关实例共享配额，超限返回 429；Resilience4j 对下游异常、指定 5xx 与超时熔断，统一回退 503 JSON。

## 3. 交易系统核心设计

### 3.1 库存四桶模型

`t_product` 使用四桶库存：

```text
available_stock  可用
locked_stock     锁定
sold_stock       已售
lost_stock       货损
```

核心恒等式：

```text
available + locked + sold + lost = 入库总量
```

典型流转：

```text
下单：       available → locked
支付成功：   预占状态 LOCKED → COMMITTED，库存数量不变
关单/取消：  locked → available
确认收货（手动或送达超时自动）：locked → sold
已发货退款： 管理员判定丢失 → locked → lost
             管理员确认全部回收 → locked → available
已收货仅退款：sold → lost
退货退款：   退货签收后 sold → available
```

防超卖由 `ProductMapper.reserveStock` 条件 UPDATE 作为根闸门：库存不足时整个下单事务回滚，不生成有效订单。

所有库存变化都写 `t_inventory_transaction`，并使用 `biz_no` + 数据库唯一约束保证幂等。

### 3.2 本地订单与支付单

业务订单与渠道支付尝试为 `1:N`：

```text
t_order_info
    └── 1:N t_payment_order
```

规则：

- 同渠道已有活跃支付单时优先复用。
- 跨渠道可以创建不同支付尝试。
- 一个业务订单最终只允许一笔有效成交，由 `t_payment_deal` 的 `order_no` / `payment_no` 双唯一键兜底。
- 首笔成交后关闭其它活跃支付尝试并对订单发 `PAYMENT_SUCCEEDED` 事件。
- 重复支付、关单后晚到支付以 `DUPLICATE_PAYMENT_DETECTED` / `PAYMENT_LATE_ARRIVED` 事件通知退款侧自动冲正，不回补库存。

### 3.3 并发与幂等

关键交易路径采用：

```text
通知去重（部分渠道回调）
        ↓
Redisson 分布式锁
        ↓
CAS 条件 UPDATE
        ↓
数据库唯一约束 / biz_no
```

项目不使用 `select ... for update` 作为关键并发控制方案。订单、支付、退款等状态推进以分布式锁 + CAS 为主。

### 3.4 退款

退款覆盖：

- 未发货取消。
- 退货退款。
- 仅退款。
- 差价退款。
- 重复支付自动冲正。
- 晚到支付自动冲正。

退款额度由服务端 `RefundPolicy` 最终核算，受理阶段冻结可退金额/数量，避免并发超退。

库存处理严格区分资金与货权：

- 未发货取消：可回补锁定库存。
- 已发货未收货 `REFUND_ONLY`：管理员受理时必须确认商品最终去向；`LOST` 执行 `locked → lost`，`RECOVERED` 执行 `locked → available`，判定完成后才发起渠道退款。
- 已收货 `REFUND_ONLY`：商品不退回，执行 `sold → lost`。
- `RETURN_AND_REFUND`：退货签收/质检后执行 `sold → available`，再发起渠道退款。
- 差价退款与系统资金冲正：不动库存。

## 4. RabbitMQ 与最终一致性

项目当前使用 `MANUAL ACK`：只有业务处理与本地消息状态回写成功后才显式确认消息。

```yaml
spring:
  rabbitmq:
    listener:
      simple:
        acknowledge-mode: manual
        default-requeue-rejected: false
        retry:
          enabled: true
          max-attempts: 4
          initial-interval: 2000
          multiplier: 3.0
          max-interval: 20000
```

消费语义：

```text
业务成功
→ markConsumed
→ Channel.basicAck(deliveryTag, false)

业务 / markConsumed / basicAck 异常
→ 异常向外抛出
→ Spring Retry
→ 重试耗尽 RejectAndDontRequeue
→ Release Queue DLX
→ Failure Queue
```

这是 **at-least-once** 语义：如果业务与 `markConsumed` 已成功，但 broker ACK 因连接故障失败，消息可能再次投递；现有订单/退款 CAS、分布式锁与 `biz_no` 幂等必须继续保留，用来安全承接重复消费。

订单超时关单和退款状态同步均采用独立失败拓扑：

```text
Event Exchange
    ↓
Delay Queue
    ↓ TTL
Dead Letter Exchange
    ↓
Release Queue
    ↓
Consumer
    ├─ success → MANUAL basicAck
    └─ retry exhausted
          ↓
     Failure Exchange
          ↓
     Failure Queue
          ↓
     人工排障 / 重放
          ↓
     Parking Lot Queue（可选人工隔离）
```

Parking Lot Queue 不配置自动消费者，不自动回灌，避免 poison message 形成失败循环。

此外还有两层保障：

- `t_local_message` Transactional Outbox：业务事务内先落 `PENDING`，事务提交后发消息，broker confirm 后置 `SENT`，消费完成后置 `CONSUMED`。
- 支付业务事件（`payment.succeeded` / `payment.duplicate` / `payment.late`）由 `payment.event.exchange` 投递，订单与退款侧用 `t_consumer_dedupe` 按 `event_id` 去重；失败进入独立的 `payment.event.failure.exchange` 与 Parking Lot。
- DB 最终一致性兜底：`TimeoutOrderCloseScheduler` 扫描超时 `NOTPAY` 订单并重新走渠道反查/关单链路，`RefundStatusSyncScheduler` 扫描 `APPROVED + PROCESSING` 退款并重新走 `queryRefundStatus`。两者均按“单条失败不阻塞整批”执行，即使 MQ 不可用、Retry 耗尽进入 Failure Queue 或消息未及时消费，数据库状态仍会持续收敛。

详细拓扑、迁移、Failure Queue 处理与回滚见 [backend/docs/RABBITMQ_OPERATIONS.md](backend/docs/RABBITMQ_OPERATIONS.md)。

### 4.1 RabbitMQ 升级注意

如果旧环境已存在以下 Release Queue：

```text
payment.order.close.release.queue
payment.refund.status-sync.release.queue
```

当前版本给它们新增了 `x-dead-letter-exchange` 和 `x-dead-letter-routing-key`。RabbitMQ Queue arguments 无法原地修改，首次升级必须按运维文档执行：

1. 停止对应消费者/应用。
2. 确认 Release Queue 内无需要保留的未处理消息，必要时先备份/转存。
3. 删除旧 Release Queue。
4. 启动应用，让 Spring AMQP 按新参数重新声明。
5. 检查 Failure Exchange / Failure Queue / Parking Lot Queue binding。

否则可能出现 `PRECONDITION_FAILED`。

## 5. 账账核对

管理员上传微信支付下载的交易账单 XLSX（`.xlsx`）后，系统同步执行“渠道交易账 vs 平台交易账”的双向账账核对，不走 MQ。前端和后端都只接受 `.xlsx`，后端使用 Apache POI 事件模型（`OPCPackage` + `XSSFReader` + `XSSFSheetXMLHandler`）流式读取真实 Excel 工作簿，不把 CSV 改后缀伪装成 XLSX：

```text
渠道账：t_bill_record（微信交易账单）
              ↕
       双向逐笔 + 汇总平衡
              ↕
平台账：t_payment_order + t_refund_order
```

支付账以 `PaymentOrder` 为权威账本，保留“订单 1:N 支付尝试”语义；优先按 `channel_order_no ↔ 微信订单号` 逐笔匹配，`order_no` 仅作辅助定位，禁止按订单号聚合后核对。退款账以 `RefundOrder.refund_no` 为主匹配键。

日切口径统一为 `Asia/Shanghai`：支付按 `paid_time` 归账，退款按 `success_time` 归账，避免创建时间、申请时间或服务器默认时区造成跨日假差异。

支持账单类型：

| 类型 | 内容 | 对账范围 |
|---|---|---|
| `ALL` | 支付 + 退款 + 撤销 | 支付与退款 |
| `SUCCESS` | 支付成功 | 支付 |
| `REFUND` | 退款 | 退款 |

差异覆盖单边账、金额/状态、串单和重复流水：

```text
PAY_CHANNEL_ONLY
PAY_LOCAL_ONLY
PAY_AMOUNT_MISMATCH
PAY_STATUS_MISMATCH
PAY_SERIAL_MISMATCH
PAY_BIZ_NO_MISMATCH
PAY_CHANNEL_DUPLICATE
PAY_LOCAL_DUPLICATE

REFUND_CHANNEL_ONLY
REFUND_LOCAL_ONLY
REFUND_AMOUNT_MISMATCH
REFUND_STATUS_MISMATCH
REFUND_CHANNEL_DUPLICATE
```

批次汇总同时核对支付笔数/金额、退款笔数/金额与净交易额：

```text
渠道净交易额 = 渠道支付金额 - 渠道退款/冲减金额
平台净交易额 = PaymentOrder.SUCCESS.paidAmount - RefundOrder.SUCCESS.refundAmount
净差额       = 渠道净交易额 - 平台净交易额
```

只有“支付笔数/金额一致 + 退款笔数/金额一致 + 净额一致 + 无 OPEN 差异”才判定 `balanced=true`，避免多笔错误金额互相抵消后被误判平账。汇总接口：`GET /api/reconciliation/imports/{importNo}/summary`。

差异列表支持“核验下钻”：`GET /api/reconciliation/discrepancies/{id}/drilldown` 同时返回渠道账 XLSX 原始行快照、平台 `PaymentOrder/RefundOrder` 候选账本记录，以及业务单号、渠道流水号、金额、状态四个维度的逐项核验结果。渠道流水在下钻时按 `import_id + record_type` 加业务单号/渠道流水号的条件 SQL 直接定位，不加载整批明细；平台账本按 paymentNo/refundNo 集合批量查询。普通账单流水接口不返回 `raw_line`，原始行仅在下钻接口中按需读取，避免大账单列表响应膨胀。批次流水 `GET /api/reconciliation/imports/{importNo}/records`、差异单 `GET /api/reconciliation/imports/{importNo}/discrepancies` 与批次列表 `GET /api/reconciliation/imports` 均为服务端分页（`page`/`size`，默认 1/10，上限 200；流水/差异按 id 升序，批次按 id 倒序），过滤条件与总数在同一 SQL 条件口径下统计。

当前主流程为**交易账账核对**，不把渠道手续费混入净交易额；手续费只在独立的**资金/结算账**口径核对（见 15.14.7）。幂等防线包括文件 SHA-256、账单日/种类互斥、Redisson 锁、数据库唯一约束、批次状态校验。

账单批次统一携带 `currency` 与 `exchange_rate` 快照：渠道拉单按渠道配置写入真实币种（Stripe 读取渠道配置，PayPal 默认 `USD`，支付宝/微信 `CNY`），同一渠道同一账单日出现多币种时拉单与对账都会直接拒绝，批次汇总返回 `currency`。当前没有汇率数据源，因此不做跨币种折算，靠“单批次单币种”保证净额不混算。

## 6. 技术栈

| 分类 | 技术 | 版本/说明 |
|---|---|---|
| Java | Java | 21 |
| 后端 | Spring Boot | 3.5.16 |
| 服务注册/配置 | Spring Cloud Alibaba Nacos | Spring Cloud Alibaba 2025.0.0.0（nacos-client 3.0.3） |
| 服务调用 | Spring Cloud OpenFeign + Spring Cloud LoadBalancer | Spring Cloud 2025.0.0 |
| ORM | MyBatis-Plus | 3.5.18 |
| 数据库 | 达梦 DM8 / DmJdbcDriver18 | 8.1.2.192 |
| Redis | Spring Data Redis + Redisson | Redisson 3.52.0 |
| MQ | RabbitMQ + Spring AMQP | Spring Boot Starter AMQP |
| 对象存储 | MinIO | 8.5.7，可选 |
| 微信 V3 | wechatpay-apache-httpclient | 0.3.0 |
| 微信 V2 | wxpay-sdk | 0.0.3 |
| 支付宝 | alipay-sdk-java | 4.22.57.ALL |
| API 文档 | springdoc-openapi（Swagger UI） | 2.10.0 |
| 调用追踪 | Micrometer Tracing（Brave）+ Zipkin | Spring Boot 3.5 官方链路，网关与 Feign 自动透传 trace |
| 日志采集 | logstash-logback-encoder + Logstash + Elasticsearch + Kibana | Logback 输出 JSON → Logstash TCP → ES 8.19 → Kibana 8.19 |
| 用户前端 | React + Vite + Ant Design | React 18 / Vite 5 / antd 5 |
| 管理前端 | React + Vite + Ant Design + xlsx + Luckysheet | React 18 |

## 7. 项目结构

```text
mall/
├── backend/                          # Maven 聚合父工程
│   ├── mall-common/                  # 共享 Web 响应、异常、认证上下文与基础配置
│   ├── mall-api-order/               # 订单契约、状态枚举与跨进程订单模型
│   ├── mall-api-payment/             # 支付应用契约、DTO/VO 与跨进程支付模型（纯契约，无 AMQP/Redis/微信 SDK）
│   ├── mall-api-user/                # 用户应用契约、DTO/VO 与跨进程领域模型
│   ├── mall-api-product/             # 商品与库存应用契约、DTO/VO 与跨进程领域模型
│   ├── mall-api-refund/              # 退款账查询契约与退款账模型（纯契约，无 MQ 实现）
│   ├── mall-remote/                  # 远程调用契约：Feign 信封解码、围栏令牌透传、调用观测与公共日志（纯 jar 库，无持久层/MQ/锁）
│   ├── mall-infra/                   # 分布式锁、Outbox、RabbitMQ 公共可靠性、微信通知验签等基础设施实现（纯 jar 库）
│   ├── mall-core/                    # BFF 远程适配器与共享配置（纯 jar 库）
│   │   ├── src/main/java/cc/ivera/
│   │   │   ├── shared/
│   │   │   ├── product/              # 商品/库存服务 OpenFeign 远程适配，无本地商品表访问
│   │   │   ├── payment/              # 仅支付服务 OpenFeign 远程适配，无支付表访问
│   │   │   ├── user/                 # 用户服务 OpenFeign 远程适配，无本地用户表访问
│   │   │   └── cart/                 # 购物车 OpenFeign 远程适配，无本地购物车表访问
│   │   ├── src/main/resources/
│   │   │   ├── application-core.yml  # 数据库/Redis/RabbitMQ/用户/商品/支付服务远程调用共享配置
│   │   │   └── mapper/
│   ├── mall-bill-service/            # 账单服务（8088）：微信账单上传、账账核对、差异查询与处理
│   ├── mall-payment-service/         # 支付服务（8086）：支付单/成交事实、微信 V2/V3、支付宝、渠道与应用配置
│   ├── mall-refund-service/          # 退款服务（8087）：退款申请/单/明细、渠道退款、状态同步与退款 MQ 消费
│   ├── mall-order-service/           # 订单服务（8085）：订单/明细/物流、下单 Saga（Seata）、请求幂等、订单关单与支付事件消费
│   ├── mall-product-service/         # 商品与库存服务（8084）：商品、库存四桶、预占、流水、Excel 导入
│   ├── mall-user-service/            # 用户领域服务（8083）：认证、会话、地址、区划、用户管理
│   ├── mall-cart-service/            # 购物车领域服务（8089）：购物车条目持久化与商品快照聚合
│   ├── mall-user-bff/                # 用户端 BFF（8081），承载用户/商品/购物车入口
│   ├── mall-admin-bff/               # 管理端 BFF（8082），不启动 MQ/定时任务
│   ├── mall-gateway/                 # 网关（8080）：路由与 CORS
│   ├── docs/
│   │   ├── DAMENG_DM8_OPERATIONS.md
│   │   └── RABBITMQ_OPERATIONS.md
│   ├── env/
│   │   ├── docker-compose.yml
│   │   ├── scripts/dm8/              # start-dm8.sh / init-dm8-sql.sh
│   │   ├── nacos/
│   │   │   ├── plugins/              # Nacos 达梦 Mapper 插件 + DM8 JDBC 驱动（挂载到容器 /home/nacos/plugins）
│   │   │   └── schema/nacos-schema.sql  # Nacos 配置库表（DB 模式专用，与业务表同库）
│   │   └── sql/dm8/schema.sql        # 业务表（唯一权威脚本）
│   └── nacos/
│       ├── config/                   # Nacos 配置源文件（各进程 yaml），需发布到 Nacos
│       └── dm-plugin/                # Nacos 达梦数据源 Mapper 插件源码（独立 Maven 工程）
├── user-ui/
│   ├── src/
│   └── tests/refresh-single-flight.test.mjs
├── admin-ui/
│   └── src/
├── AGENTS.md
└── README.md
```

## 8. 数据库

统一建表脚本：

```text
backend/env/sql/dm8/schema.sql
```

当前脚本创建 29 张业务表：

```text
t_payment_channel
t_payment_app
t_order_info
t_payment_info
t_product_spu
t_product_spu_attr
t_product_spec_group
t_product_spec_value
t_product
t_refund_info
t_user
t_password_reset_request
t_order_item
t_refund_order
t_refund_item
t_payment_order
t_payment_deal
t_inventory_reservation
t_inventory_transaction
t_stock_import
t_order_shipment
t_bill_import
t_bill_record
t_bill_reconcile_discrepancy
t_local_message
t_consumer_dedupe
t_region
t_shipping_address
t_cart_item
```

脚本是当前数据库结构的唯一权威版本，重复执行前会处理既有对象，效果接近清库重建。生产环境执行前务必备份数据并评估 DROP 行为。

## 9. 环境要求

建议：

- JDK 21（后端编译与运行；`maven-compiler-plugin` 使用 `release 21`）。
- Maven 3.6+，且 `JAVA_HOME` 指向 JDK 21（否则 `release 21` 编译失败）。
- Node.js 18+。
- Docker / Docker Compose（DM8、Seata 容器）。
- Nacos 3.x（服务注册与配置中心，默认 `127.0.0.1:8848`，需同时开放 gRPC 端口 `9848`）。
- Redis 5.0+。
- RabbitMQ 3.7+。
- Seata Server 2.6.0（TC，默认 `127.0.0.1:8091`）；以 DB 存储模式运行，配置中心与注册中心都用 Nacos（Data ID `seataServer.properties`，分组 `SEATA_GROUP`），元数据落在 DM8 的 `global_table` / `branch_table` / `lock_table` / `distributed_lock`；启动 `mall-order-service` 前需先启动。
- Zipkin 3（调用追踪收集与 UI，默认 `127.0.0.1:9411`）。
- Elasticsearch 8.x / Logstash 8.x / Kibana 8.x（日志采集与检索，默认 `9200` / `5000` / `5601`；三个容器合计约 2.5-3 GB 内存）。
- MinIO：仅当 `stock.import.storage=minio` 时需要。

## 10. 快速启动

### 10.1 启动基础设施（DM8 / Redis / RabbitMQ / Nacos / Seata TC / Zipkin / ELK）

首次启动前把 DM8 JDBC 驱动放进 Seata 配置目录（官方镜像不含该驱动，仓库不提交二进制 jar）：

```powershell
cd backend\env
New-Item -ItemType Directory -Force seata\lib | Out-Null
Copy-Item "$env:USERPROFILE\.m2\repository\com\dameng\DmJdbcDriver18\8.1.2.192\DmJdbcDriver18-8.1.2.192.jar" seata\lib\
```

然后启动全部容器：

```powershell
docker compose -f docker-compose.yml up -d
```

五个容器端口：DM8 `5236`、Redis `6379`、RabbitMQ `5672`（管理台 `15672`）、Nacos `8848`（gRPC `9848`、控制台 `8880`）、
Seata TC `8091`（该镜像不含 Web 控制台）。

可观测性容器端口：Zipkin `9411`、Elasticsearch `9200`、Logstash TCP `5000`（应用日志入口）、Kibana `5601`。

追踪与日志链路：

```text
调用追踪：浏览器/前端 → mall-gateway → BFF → 领域服务（Feign）
          Micrometer Tracing（Brave）自动埋点，span 上报 Zipkin http://localhost:9411

日志采集：各进程 Logback → JSON 行 → Logstash TCP 5000 → Elasticsearch 索引 mall-logs-YYYY.MM.DD → Kibana
```

各进程的追踪与日志配置都在各自 `application.yml`（见 10.2），默认指向本机 `127.0.0.1`：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `ZIPKIN_ENDPOINT` | `http://127.0.0.1:9411/api/v2/spans` | Zipkin 上报地址；指向不可达地址不会阻塞业务请求 |
| `TRACING_SAMPLING_PROBABILITY` | `1.0` | 采样率，本地全量采集；生产按需调低 |
| `LOGSTASH_DESTINATION` | `127.0.0.1:5000` | Logstash TCP 地址；Logstash 未启动时应用只打印重连告警，不影响业务 |

Kibana（`http://localhost:5601`）已预置日志可视化：Data View `mall-logs-*`（名称「商城应用日志」，时间字段 `@timestamp`，
已设为默认）与仪表板 **商城日志概览**（`http://localhost:5601/app/dashboards#/view/mall-log-overview`），面板为
「日志级别分布」饼图、「应用日志量」表格、「日志时间趋势（按级别）」堆叠柱状图。Kibana 全局设置已调整为
`dateFormat:tz = Asia/Shanghai`（时间按东八区显示）与 `timepicker:timeDefaults = now-24h → now`（Discover 默认看最近 24 小时），
避免默认 15 分钟窗口看不到历史日志。进入 **Discover** 可直接按时间浏览日志。

这些对象存放在 ES 的 `.kibana` 索引中，随 `elasticsearch-data` 卷持久化；ES 数据卷被清空后，用仓库内的导出文件一次性恢复：

```powershell
curl.exe -s -X POST "http://127.0.0.1:5601/api/saved_objects/_import?overwrite=true" -H "kbn-xsrf: true" `
  --form file=@backend\env\kibana\mall-logs-dashboard.ndjson
```

每个日志文档都带 `app`（应用名）、`level`、`logger_name`、`message`、`thread_name` 与 `traceId` / `spanId`。
常见检索：`app: "mall-order-service"` 过滤单个应用，`level: "ERROR"` 只看错误，`traceId: "<traceId>"` 定位一次调用的全链路日志，
再到 Zipkin 用同一 traceId 看调用链。
ES/Kibana/Logstash 镜像、端口与 JVM 堆可用 `ELASTICSEARCH_IMAGE`、`ELASTICSEARCH_PORT`、`ES_JAVA_OPTS`、
`LOGSTASH_IMAGE`、`LOGSTASH_TCP_PORT`、`LS_JAVA_OPTS`、`KIBANA_IMAGE`、`KIBANA_PORT`、`ZIPKIN_IMAGE`、`ZIPKIN_PORT` 覆盖。
日志索引数据保存在 `elasticsearch-data` 卷中；ES 以单节点、关闭安全认证的方式运行，仅适用于本地开发。

Seata Server 以 **DB 存储模式**运行（`store.mode=db`），配置中心与注册中心都是 Nacos：`backend/env/seata/application.yml`
只保留引导配置（`config.type=nacos` / `registry.type=nacos`、Data ID `seataServer.properties`、分组 `SEATA_GROUP`、
集群 `default`），实际存储配置以 Nacos 中的 `seataServer.properties` 为准，仓库镜像为
`backend/nacos/config/seataServer.properties`（`store.db.dbType=dm`，连接 compose 内 DM8）。元数据落在 `global_table` /
`branch_table` / `lock_table` / `distributed_lock`，建表语句在 `backend/env/sql/dm8/schema.sql`。修改存储配置时在 Nacos
控制台（`http://localhost:8880`）编辑该 Data ID 后重启 TC 即可；`mall-order-service` 通过 Nacos 发现 `seata-server`
（集群 `default`），无需直连地址。驱动路径可用 `DM_JDBC_JAR` 覆盖，镜像与端口可用 `SEATA_IMAGE` / `SEATA_HOST_PORT`
覆盖。

> Docker Desktop for Windows 不路由宿主机到容器 IP：TC 在 Nacos 注册的是容器地址（如 `172.19.0.6:8091`），宿主机直接运行
> `mall-order-service` 时会出现 `can not connect to [172.x.x.x:8091]`。这是本地容器网络限制，不是 Seata 配置问题——Linux
> 宿主机或客户端与 TC 处于同一容器网络时正常；本地验证请改用已发布端口 `127.0.0.1:8091`。

> Nacos 3.x 的控制台已拆到独立端口：浏览器访问 `http://localhost:8880/`，默认账号 `nacos / nacos`。
> `8848` 只提供 HTTP API（上下文 `/nacos`）与 gRPC `9848`；直接打开 `http://localhost:8848/nacos/` 只会返回
> “Nacos Console default port is 8080” 的提示文本，这是 3.x 的预期行为，不是启动故障。
> 如需修改控制台映射端口，设置 `NACOS_CONSOLE_HOST_PORT` 后重新执行 `docker compose up -d nacos`。

RabbitMQ 管理台默认账号 `mall / Cpc2026#@Mq`；Redis 密码 `cpc!23#@`；Nacos 默认账号 `nacos / nacos`（与 `application.yml` 中 `NACOS_USERNAME` / `NACOS_PASSWORD` 一致）。

Nacos 镜像使用 `nacos/nacos-server:v3.0.3`，单机模式，配置以 **DB 模式**存储在 compose 内的 DM8（`SYSDBA` 库），已开启鉴权。
可用 `NACOS_IMAGE`、`NACOS_PORT`、`NACOS_GRPC_PORT`、`NACOS_AUTH_TOKEN`、`NACOS_AUTH_IDENTITY_KEY`、`NACOS_AUTH_IDENTITY_VALUE`
等环境变量覆盖。服务注册/配置中心默认地址为 `127.0.0.1:8848`，连接信息由 `NACOS_SERVER_ADDR` / `NACOS_USERNAME` /
`NACOS_PASSWORD` / `NACOS_NAMESPACE` / `NACOS_GROUP` 控制。

DB 模式依赖两项额外准备（缺一 Nacos 无法启动）：

1. **达梦 Mapper 插件**：官方镜像只内置 MySQL 方言，需构建 `backend/nacos/dm-plugin` 并把产物和 DM8 JDBC 驱动放进
   `backend/env/nacos/plugins/`（该目录挂载到容器 `/home/nacos/plugins`）：

   ```powershell
   mvn -f backend/nacos/dm-plugin/pom.xml package
   Copy-Item backend/nacos/dm-plugin/target/nacos-dm-mapper-1.0.0.jar backend/env/nacos/plugins/
   Copy-Item "$env:USERPROFILE\.m2\repository\com\dameng\DmJdbcDriver18\8.1.2.192\DmJdbcDriver18-8.1.2.192.jar" backend/env/nacos/plugins/
   ```

   compose 中通过 `SPRING_DATASOURCE_PLATFORM=dm`、`DB_URL_0=jdbc:dm://dm8:5236?schema=SYSDBA`、
   `DB_POOL_CONFIG_DRIVERCLASSNAME=dm.jdbc.driver.DmDriver` 指向达梦。构建用 JDK 21（与后端一致），
   但插件产物固定为 Java 17 字节码：`nacos/nacos-server:v3.0.3` 镜像自带 JDK 17.0.16，用 21 编译会在容器内报
   `UnsupportedClassVersionError`。

2. **Nacos 配置库表**：Nacos 不会自动建表，首次启动前执行 `backend/env/nacos/schema/nacos-schema.sql`（可重复执行，等同
   重置 Nacos 配置库）。它刻意不放在 `env/sql/dm8/` 下，避免被 `init-dm8-sql.sh` 的 `*.sql` 通配连带执行；
   `env/sql/dm8/schema.sql` 仍是业务表的唯一权威脚本。

配置本身仍需手动发布，首次启动后把 `backend/nacos/config/` 下的各进程 `<应用名>.yaml` 按同名
Data ID、`yaml` 格式发布到同一 namespace / group：

```text
backend/nacos/config/mall-gateway.yaml         # 网关路由、CORS 与 actuator
backend/nacos/config/mall-user-bff.yaml
backend/nacos/config/mall-admin-bff.yaml
backend/nacos/config/mall-user-service.yaml
backend/nacos/config/mall-cart-service.yaml
backend/nacos/config/mall-product-service.yaml
backend/nacos/config/mall-order-service.yaml
backend/nacos/config/mall-payment-service.yaml
backend/nacos/config/mall-refund-service.yaml
backend/nacos/config/mall-bill-service.yaml
backend/nacos/config/seataServer.properties    # Seata TC 存储配置：Data ID 同名、group=SEATA_GROUP、properties 格式
```

各进程通过 `spring.config.import: optional:nacos:...` 导入；`optional:` 保证 Nacos 不可达时仍能用本地
`application.yml` 中的同值配置启动。需要完全脱离 Nacos 时设置 `NACOS_ENABLED=false`，并为 Feign 指定
`USER_SERVICE_BASE_URL` / `PRODUCT_SERVICE_BASE_URL` / `CART_SERVICE_BASE_URL` / `ORDER_SERVICE_BASE_URL` / `PAYMENT_SERVICE_BASE_URL` /
`REFUND_SERVICE_BASE_URL`，同时用 `MALL_*_URI`（如 `MALL_USER_BFF_URI=http://127.0.0.1:8081`）覆盖网关的 `lb://` 路由。

容器健康后，执行初始化脚本：

```bash
cd backend
bash env/scripts/dm8/start-dm8.sh
```

脚本会等待 DM8 健康检查通过，并只在 6 张必需业务表缺失时才按文件名顺序执行 `env/sql/dm8/*.sql`
（表齐全时跳过，不触碰已有数据）。等价的手工入口是 `bash env/scripts/dm8/init-dm8-sql.sh`，加 `--if-missing` 即为
`start-dm8.sh` 的调用方式；不加参数则强制破坏性重建。Nacos 配置库表不在该脚本范围内，需单独执行
`env/nacos/schema/nacos-schema.sql`（见下文 Nacos 段落）。

开发脚本中包含初始化管理员种子账号，生产部署前必须替换默认凭据。

本版本包含退款商品去向与账账核对字段/索引升级。**存量数据库已有业务数据时不要重新执行完整 `schema.sql`（会清表）**。执行前先通过 `USER_TAB_COLUMNS` / `USER_INDEXES` 确认对象不存在，然后一次性补齐：

```sql
ALTER TABLE t_refund_order ADD goods_disposition VARCHAR(20);
COMMENT ON COLUMN t_refund_order.goods_disposition IS '已发货退款商品去向：LOST-商品丢失/无法回收，RECOVERED-商品已全部回收';

ALTER TABLE t_bill_reconcile_discrepancy ADD local_biz_no VARCHAR(50);
ALTER TABLE t_bill_reconcile_discrepancy ADD local_ledger_no VARCHAR(64);
ALTER TABLE t_bill_reconcile_discrepancy ADD local_serial_no VARCHAR(64);

COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_biz_no IS '平台侧业务单号：支付为订单号，退款为退款单号';
COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_ledger_no IS '平台账本单号：支付为payment_no，退款为refund_no';
COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_serial_no IS '平台记录的渠道流水号：支付为channel_order_no；退款当前可为空';

CREATE INDEX idx_payment_order_channel_status_paid_time
ON t_payment_order(channel, status, paid_time);

CREATE INDEX idx_refund_order_status_success_time
ON t_refund_order(status, success_time);

CREATE INDEX idx_bill_record_import_serial
ON t_bill_record(import_id, channel_serial_no);
```

本版本新增资金/结算账与账单手续费字段，存量库还需补齐：

```sql
ALTER TABLE t_bill_record ADD fee_amount INT DEFAULT 0 NOT NULL;
COMMENT ON COLUMN t_bill_record.fee_amount IS '渠道手续费(分)，仅资金/结算账核对使用，不计入交易账净额';
```

`t_payout` 与 `t_payout_reconcile_discrepancy` 两张新表及其索引/触发器 DDL 直接取自最新 `schema.sql` 对应段落；已存在则跳过。`t_payment_channel.key_version` 的升级见支付凭据轮换说明。

前两个组合索引服务于按账单日扫描平台支付/退款成功账，避免数据量增大后对 `paid_time` / `success_time` 做大范围扫描。`idx_bill_record_import_serial` 服务于对账差异下钻：单批流水达到数十万行时，按 `import_id + channel_serial_no` 定位渠道流水，避免批次内顺序扫描；`biz_no` 分支已有 `idx_bill_record_biz_no`。已经存在的字段或索引不要重复执行对应 DDL。

全新环境直接执行最新 `schema.sql` 即可。

### 10.2 配置后端

主要配置文件：

```text
backend/mall-core/src/main/resources/application-core.yml         # 两个 BFF 的共享配置与用户/商品/购物车远程客户端配置
backend/mall-user-service/src/main/resources/application.yml      # 端口 8083、用户服务自有 DM8/Redis/JWT 配置
backend/mall-product-service/src/main/resources/application.yml   # 端口 8084、商品服务自有 DM8 与库存导入存储配置
backend/mall-order-service/src/main/resources/application.yml     # 端口 8085、订单服务自有 DM8/Redis/RabbitMQ、用户/商品/支付远程地址、Seata Saga 客户端与下单幂等参数
backend/mall-payment-service/src/main/resources/application.yml   # 端口 8086、支付服务自有 DM8/Redis/RabbitMQ、支付渠道与订单服务远程地址配置
backend/mall-refund-service/src/main/resources/application.yml    # 端口 8087、退款服务自有 DM8/Redis/RabbitMQ、订单/支付/商品服务远程地址配置
backend/mall-bill-service/src/main/resources/application.yml      # 端口 8088、账单服务自有 DM8/Redis、用户/支付/退款服务远程地址配置
backend/mall-user-bff/src/main/resources/application.yml          # 端口 8081、应用名
backend/mall-admin-bff/src/main/resources/application.yml         # 端口 8082、应用名、关闭 MQ 监听
backend/mall-remote/src/main/resources/logback-spring.xml         # 公共日志配置（控制台 + Logstash JSON），依赖 mall-remote 的进程自动生效
backend/mall-product-service/src/main/resources/logback-spring.xml # 商品服务日志配置（不依赖 mall-infra，内容与上面一致）
backend/mall-gateway/src/main/resources/logback-spring.xml         # 网关日志配置（独立工程，内容与上面一致）
```

重点配置：

| 配置 | 说明 |
|---|---|
| `spring.datasource.*` | DM8 连接；按限界上下文使用独立 schema/账号，支持 `DM_HOST/DM_PORT` 与各域 `DM_<域>_SCHEMA` / `DM_<域>_USER` / `DM_<域>_PASSWORD`（域为 `USER`、`CART`、`PRODUCT`、`ORDER`、`PAYMENT`、`REFUND`、`BILL`），密码未单独设置时回退 `DM_PASSWORD` |
| `spring.data.redis.*` | Redis |
| `spring.cloud.nacos.discovery.*` / `spring.cloud.nacos.config.*` | 服务注册与配置中心连接，默认 `127.0.0.1:8848`；`NACOS_ENABLED=false` 时同时关闭注册与配置导入 |
| `spring.config.import` | `optional:nacos:<应用名>.yaml`；BFF 额外先导入 `classpath:application-core.yml` |
| `spring.cloud.openfeign.client.config.default.*` | 内部 Feign 调用默认连接/读取超时 3000/10000ms；`mall-product-service` 读超时覆盖为 30000ms |
| `user.service.base-url` / `product.service.base-url` / `payment.service.base-url` / `order.service.base-url` / `refund.service.base-url` | Feign 直连地址覆盖项，对应 `USER_SERVICE_BASE_URL` / `PRODUCT_SERVICE_BASE_URL` / `PAYMENT_SERVICE_BASE_URL` / `ORDER_SERVICE_BASE_URL` / `REFUND_SERVICE_BASE_URL`；默认留空，走 Nacos 服务发现 + LoadBalancer |
| JVM 时区 | 由 `cc.ivera.shared.infrastructure.config.TimeZoneConfig` 在各服务启动时统一设置为 `Asia/Shanghai`，与 DM8 会话时区、账务日切口径一致；不依赖宿主机时区，也无需额外启动参数 |
| `spring.rabbitmq.*` | RabbitMQ、publisher confirm/returns、listener retry/MANUAL ACK |
| `payment.auth.*` | Access/Refresh TTL、JWT Secret |
| `payment.order.expire-minutes` | 未支付订单超时与 Order Close 延迟队列 TTL |
| `payment.order.timeout-scan-ms` | 订单服务 `TimeoutOrderCloseScheduler` DB 兜底扫描周期，默认 60000ms |
| `payment.order.timeout-close-enabled` | 订单超时关单扫描总开关，默认 `true`；多实例部署时可只在一台开启 |
| `coupon.expiry-notice.enabled` | 优惠券到期站内提醒扫描开关，默认 `true`（`COUPON_EXPIRY_NOTICE_ENABLED`） |
| `coupon.expiry-notice.ahead-hours` | 到期前提醒窗口，默认 `24` 小时（`COUPON_EXPIRY_NOTICE_AHEAD_HOURS`） |
| `coupon.expiry-notice.scan-ms` | 优惠券到期提醒扫描周期，默认 `300000ms`（`COUPON_EXPIRY_NOTICE_SCAN_MS`） |
| `logistics.mock.enabled` | 模拟物流推进任务开关，默认 `true`；生产或接入真实物流时置为 `false` |
| `order.auto-receipt.enabled` | 送达超时自动确认收货开关，默认 `true`，独立于模拟物流开关 |
| `order.auto-receipt.timeout-ms` | 送达后等待用户确认收货的时限，默认 `604800000`（7 天） |
| `order.auto-receipt.scan-ms` | 自动确认收货 DB 扫描周期，默认 `60000ms` |
| `SEATA_ENABLED` | 是否启用 Seata 客户端，默认 `true` |
| `SEATA_TX_GROUP` | Seata 事务分组，默认 `mall_tx_group`；由 `seata.service.vgroup-mapping` 映射到集群 `default` |
| `seata.registry.nacos.*` | 订单服务通过 Nacos 发现 TC（服务名 `seata-server`、分组 `SEATA_GROUP`、集群 `default`），连接信息复用 `NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD` |
| `SEATA_SAGA_ENABLED` | 是否启用 Saga 状态机，默认 `true` |
| `order.request.clean-scan-ms` | 过期下单幂等记录清理周期，默认 `60000ms` |
| `order.request.ttl-hours` | 下单幂等记录 `t_order_request` 保留时长，默认 24 小时 |
| `order.saga-history.clean-enabled` | Seata Saga 成功终态实例历史清理总开关，默认 `false`，由 `@ConditionalOnProperty` 控制；开启前需先备份 |
| `order.saga-history.retention-days` | Saga 成功终态实例保留天数，默认 `30` |
| `order.saga-history.clean-scan-ms` | `SagaHistoryCleanupScheduler` 扫描周期，默认 `600000ms`（10 分钟） |
| `local-message.clean-scan-ms` | 已消费 Outbox（7 天）与消费去重（30 天）清理周期，默认 `600000ms` |
| `payment.refund.status-sync-delay-ms` | Refund Sync MQ 延迟时间，默认 60000ms |
| `payment.refund.status-sync-scan-ms` | `RefundStatusSyncScheduler` DB 兜底扫描周期，默认 60000ms |
| `refund.status-sync-enabled` | 退款状态同步兜底扫描总开关，默认 `true`；多实例部署时可只在一台开启 |
| `stock.import.storage` | 商品服务 Excel 导入存储：`local` / `minio` |
| `stock.import.dir` | 商品服务本地 Excel 存储目录 |
| `stock.import.minio.*` | 商品服务 MinIO endpoint/凭据/bucket |
| `management.zipkin.tracing.endpoint` | Zipkin 上报地址，默认 `http://127.0.0.1:9411/api/v2/spans`，由 `ZIPKIN_ENDPOINT` 覆盖 |
| `management.tracing.sampling.probability` | 链路采样率，默认 `1.0`，由 `TRACING_SAMPLING_PROBABILITY` 覆盖 |
| `logging.logstash.destination` | Logstash TCP 地址，默认 `127.0.0.1:5000`，由 `LOGSTASH_DESTINATION` 覆盖；由 `logback-spring.xml` 读取 |
| `mybatis-plus.configuration.log-impl` | 统一为 `org.apache.ibatis.logging.slf4j.Slf4jImpl`，SQL 走应用日志体系而不再直写 stdout；默认 `info` 级别不输出 SQL，需要排查时把对应 Mapper 包日志级别调为 `debug` |

生产环境不要直接沿用仓库中的开发凭据、JWT Secret、数据库密码、Redis 密码、MinIO 凭据或支付密钥。凭据全部带同名环境变量占位符；当激活 `prod` profile 时，`ProductionSecretGuard` 会在启动阶段校验 DM / RabbitMQ / Redis 口令、`payment.auth.jwt-secret`、`stock.import.minio.secret-key` 与 `spring.cloud.nacos.password`，为空或仍等于仓库默认值即启动失败（异常只输出配置键名，不输出口令明文）。

### 10.3 启动用户服务、商品服务、订单服务、支付服务、退款服务、账单服务、BFF 与网关

`backend` 是 Maven 聚合工程，`mall-core`、`mall-remote`、`mall-api-*`、`mall-infra` 是纯 jar 库，不单独启动；当前有九个可运行进程：

| 进程 | 端口 | 职责 |
|---|---|---|
| `mall-user-service` | 8083 | 用户注册登录、双 Token 会话、地址、区划、用户管理、密码重置；用户表和用户会话唯一写者 |
| `mall-cart-service` | 8089 | 购物车条目增删改查、勾选、已选清理与商品快照聚合；购物车表唯一写者 |
| `mall-product-service` | 8084 | 商品 CRUD、库存四桶、预占/提交/释放/结转已售、退款回补与货损核销、库存流水与 Excel 导入；商品与库存表唯一写者 |
| `mall-order-service` | 8085 | 订单/明细/物流、下单 Saga（Seata）与 `Idempotency-Key` 幂等、订单关单与支付事件消费、超时扫描与物流模拟；订单表与 `t_order_request` 唯一写者；`seata_state_machine_*` / `seata_state_inst` 由 Seata 状态机引擎维护 |
| `mall-payment-service` | 8086 | 支付单与成交事实、微信 V2/V3、支付宝、支付渠道/应用配置；支付表唯一写者，统一收口全部渠道支付与退款 Webhook，验签解析后写 Outbox 并中继 `REFUND_CHANNEL_NOTIFIED`；不消费 MQ |
| `mall-refund-service` | 8087 | 退款申请/单/明细、渠道退款编排、退款状态同步；退款表唯一写者，消费支付事件与 `REFUND_CHANNEL_NOTIFIED` 退款通知并执行退款扫描 |
| `mall-bill-service` | 8088 | 微信交易账单导入、渠道账与平台支付/退款账逐笔核对、差异查询与人工处理；账单表唯一写者，不消费 MQ、不执行定时任务 |
| `mall-user-bff` | 8081 | 用户/商品/购物车等剩余 Controller；不再承载订单、对账与 Outbox 中继 |
| `mall-admin-bff` | 8082 | 管理侧剩余 Controller；`spring.rabbitmq.listener.simple.auto-startup=false`，不消费 MQ |
| `mall-gateway` | 8080 | 统一入口与 CORS；退款申请/查询/取消 → refund-service；支付与退款渠道回调 → payment-service；`/api/admin/order/**` 与订单前台路径 → order-service；`/api/reconciliation/**` → bill-service；`/api/admin/**` → admin-bff；其余 → user-bff；CORS 允许来源由 `CORS_ALLOWED_ORIGINS` 控制，默认 `http://localhost:3000,http://localhost:3002` |

```powershell
# 先安装多模块依赖，再分别启动九个进程（各开一个终端）
cd backend
mvn -DskipTests install

# Nacos 服务注册与配置中心（默认 127.0.0.1:8848）；完全脱离 Nacos 时改为 $env:NACOS_ENABLED='false'
$env:NACOS_SERVER_ADDR='127.0.0.1:8848'

# 1) 用户领域服务（8083）
mvn -pl mall-user-service spring-boot:run

# 2) 购物车领域服务（8089）
mvn -pl mall-cart-service spring-boot:run

# 3) 商品与库存服务（8084）
mvn -pl mall-product-service spring-boot:run

# 4) 订单服务（8085）
mvn -pl mall-order-service spring-boot:run

# 5) 支付服务（8086）
mvn -pl mall-payment-service spring-boot:run

# 6) 退款服务（8087）
mvn -pl mall-refund-service spring-boot:run

# 7) 账单服务（8088）
mvn -pl mall-bill-service spring-boot:run

# 8) 用户端 BFF（8081）
mvn -pl mall-user-bff spring-boot:run

# 9) 管理端 BFF（8082）
mvn -pl mall-admin-bff spring-boot:run

# 10) 网关（8080，统一入口与 CORS）
mvn -pl mall-gateway spring-boot:run
```

已打包出 `target/*.jar` 时，也可用仓库脚本一键启停（Windows PowerShell）。注意 JAR 方式会占用 `target`，执行 `mvn clean` 前需先停止服务：

```powershell
powershell -ExecutionPolicy Bypass -File backend/scripts/start-services.ps1
powershell -ExecutionPolicy Bypass -File backend/scripts/stop-services.ps1
```

访问：

```text
API:          http://localhost:8080          （经网关按前缀转发）
Swagger:      http://localhost:8080/swagger-ui.html
OpenAPI:      http://localhost:8080/v3/api-docs
Zipkin:       http://localhost:9411          （调用链查询，按服务名/耗时筛选）
Kibana:       http://localhost:5601          （日志检索，默认 Data View：商城应用日志 mall-logs-*）
用户端 BFF:    http://localhost:8081          （仅供本地排障，前端不要直连）
管理端 BFF:    http://localhost:8082          （仅供本地排障，前端不要直连）
用户领域服务:  http://localhost:8083          （仅供服务间调用与本地排障）
购物车领域服务: http://localhost:8089          （仅供服务间调用与本地排障）
商品库存服务:  http://localhost:8084          （仅供服务间调用与本地排障）
订单服务:      http://localhost:8085          （仅供服务间调用与本地排障）
支付服务:      http://localhost:8086          （仅供服务间调用与本地排障）
退款服务:      http://localhost:8087          （仅供服务间调用与本地排障）
用户服务、购物车服务、商品服务、订单服务、支付服务、退款服务、账单服务与 BFF 端口可用 `SERVER_PORT` 覆盖。默认所有进程向 Nacos 注册并通过服务名互相发现：内部调用由 OpenFeign + LoadBalancer 完成，网关路由使用 `lb://`。需要直连时可显式设置 `USER_SERVICE_BASE_URL`、`CART_SERVICE_BASE_URL`、`PRODUCT_SERVICE_BASE_URL`、`ORDER_SERVICE_BASE_URL`、`PAYMENT_SERVICE_BASE_URL`、`REFUND_SERVICE_BASE_URL`；网关可用 `MALL_USER_BFF_URI`、`MALL_ADMIN_BFF_URI`、`MALL_BILL_SERVICE_URI`、`MALL_ORDER_SERVICE_URI`、`MALL_PAYMENT_SERVICE_URI`、`MALL_REFUND_SERVICE_URI` 覆盖 `lb://` 默认值。`NACOS_ENABLED=false` 时注册与配置导入同时关闭。`/internal/**` 不经过网关。各领域服务使用独立 DM8 schema/账号（`MALL_USER`、`MALL_CART`、`MALL_PRODUCT`、`MALL_ORDER`、`MALL_PAYMENT`、`MALL_REFUND`、`MALL_BILL`），建号与迁移见第 15 章与 `backend/docs/DAMENG_DM8_OPERATIONS.md`。
```

用户服务、商品服务、订单服务、支付服务、退款服务、账单服务与 BFF 端口可用 `SERVER_PORT` 覆盖；BFF 用 `USER_SERVICE_BASE_URL`、`PRODUCT_SERVICE_BASE_URL`、`MALL_PAYMENT_SERVICE_URI`、`REFUND_SERVICE_BASE_URL` 分别指定用户、商品、支付与退款服务地址，订单服务用 `USER_SERVICE_BASE_URL`、`PRODUCT_SERVICE_BASE_URL`、`PAYMENT_SERVICE_BASE_URL` 指定用户、商品与支付服务地址，支付/退款服务用 `ORDER_SERVICE_BASE_URL` 指定订单服务地址，账单服务用 `USER_SERVICE_BASE_URL`、`PAYMENT_SERVICE_BASE_URL`、`REFUND_SERVICE_BASE_URL` 指定用户、支付与退款服务地址。网关分别用 `MALL_USER_BFF_URI`（默认 `http://127.0.0.1:8081`）、`MALL_ADMIN_BFF_URI`（默认 `http://127.0.0.1:8082`）、`MALL_BILL_SERVICE_URI`（默认 `http://127.0.0.1:8088`）、`MALL_ORDER_SERVICE_URI`（默认 `http://127.0.0.1:8085`）、`MALL_PAYMENT_SERVICE_URI`（默认 `http://127.0.0.1:8086`）、`MALL_REFUND_SERVICE_URI`（默认 `http://127.0.0.1:8087`）指定后端地址。`/internal/**` 不经过网关。各领域服务使用独立 DM8 schema/账号（`MALL_USER`、`MALL_CART`、`MALL_PRODUCT`、`MALL_ORDER`、`MALL_PAYMENT`、`MALL_REFUND`、`MALL_BILL`），建号与迁移见第 15 章与 `backend/docs/DAMENG_DM8_OPERATIONS.md`。

### 10.4 启动用户商城

```powershell
cd user-ui
npm install
npm run dev
```

访问：

```text
http://localhost:3000
```

主要路由：

```text
/
/login
/cart
/orders
/refund-applications
/account
/addresses
/success
```

### 10.5 启动管理后台

```powershell
cd admin-ui
npm install
npm run dev
```

访问：

```text
http://localhost:3002
```

主要路由：

```text
/admin/orders
/admin/shipping
/admin/products
/admin/refunds
/admin/users
/admin/reset-requests
/admin/reset-password
/admin/stock-maintenance
/admin/stock-edit/:id
/admin/download
/admin/payment-config
/admin/reconciliation
```

前端请求基地址由 `VITE_API_BASE_URL` 控制：开发环境未设置时默认 `http://localhost:8080`；生产构建未设置时使用同源空 baseURL（由 Nginx 反向代理 `/api`），不会回退到访问者本机 `localhost`。管理端“前台首页”跳转地址可用 `VITE_USER_UI_URL` 覆盖（默认 `http://localhost:3000`）。

### 10.6 Stripe CLI 与本地 Webhook 调试

本地收银台使用 Stripe Checkout 托管支付，支付成功与退款结果依赖 Stripe Webhook 异步回调。`localhost` 无法被 Stripe 直接访问，开发时需通过 Stripe CLI 建立本地转发。

安装方式以官方文档为准：<https://docs.stripe.com/stripe-cli>

- **Windows**：`scoop install stripe`；或从 [GitHub Releases](https://github.com/stripe/stripe-cli/releases) 下载 `stripe_*_windows_x86_64.zip` 解压后使用。
- **macOS**：`brew install stripe/stripe-cli/stripe`。
- **Linux**：按官方文档使用 apt/yum 或下载二进制包。

登录 Stripe CLI（二选一）：

```powershell
# 交互式登录（浏览器授权）
stripe login

# 或直接使用 Stripe Dashboard 的测试密钥，无需交互登录
stripe listen --api-key sk_test_xxx
```

启动本地转发（仓库已提供脚本 [backend/scripts/stripe-listen.ps1](backend/scripts/stripe-listen.ps1)）：

```powershell
powershell -ExecutionPolicy Bypass -File backend/scripts/stripe-listen.ps1
```

等价命令：

```powershell
stripe listen --forward-to http://127.0.0.1:8080/api/stripe-pay/webhook --events "checkout.session.completed,checkout.session.async_payment_succeeded,refund.created,refund.updated,charge.refund.updated"
```

配置签名密钥：

1. CLI 启动后会输出 `whsec_...`，复制到管理后台“支付配置 → STRIPE → Stripe Webhook Secret”，保存后自动重载缓存；直接改库时需调用 `POST /api/payment-config/reload`。
2. `whsec_...` 只能由 Stripe 生成，不要自行编造；CLI 进程需保持运行，关闭后本地回调不再送达。
3. 测试支付使用卡号 `4242 4242 4242 4242`，任意未来有效期与 CVC。

生产环境改用 Dashboard 端点：Developers → Webhooks → Add endpoint，URL 填 `https://<你的域名>/api/stripe-pay/webhook`，勾选同一组事件，创建后在 Signing secret 处 Reveal 并填入支付配置。测试模式入口：<https://dashboard.stripe.com/test/webhooks>。

## 11. 测试与构建

### 后端

后端测试由纯域策略、Mockito 应用服务/基础设施、MQ 消费者、控制器/拦截器安全守卫与 ArchUnit 架构守护组成，覆盖退款防超退、库存四桶、支付成交与晚到支付、账账核对、Outbox、Saga 历史清理、认证轮换、鉴权白名单、订单归属校验和分布式锁。总计 **103 条**（含 14 条 ArchUnit），全部不启动 Spring、不依赖 DM8；明细见第 15.19 节。`mall-infra` 为跨域共享库，不适用四层依赖规则，未加 ArchUnit。

```powershell
cd backend
mvn clean test
```

### 用户前端

```powershell
cd user-ui
npm run test:logic
npm run build
```

`test:logic` 当前验证并发 401 下 Refresh Token single-flight。

### 管理后台

```powershell
cd admin-ui
npm run build
```

`user-ui` 逻辑测试：`node --test "tests/*.test.mjs"`（6 条：`refresh-single-flight` 并发单飞、`refund-quota` 可退数量/金额/尾差/边界）；`admin-ui` 同样用 Node 原生 `node --test` 驱动（3 条：`stock-aoa` 库存 Excel 导入 AOA 校验）。

### CI

`.github/workflows/ci.yml` 在 push 到 `main` 与 PR 时执行，`concurrency` 自动取消旧流水线防止快速连续推送浪费 Runner：后端 `mvn -B -ntp -T 1C clean test`（并行安静构建，`timeout-minutes: 15`，JDK 21）；前端矩阵（`timeout-minutes: 10`）：`user-ui` 与 `admin-ui` 各执行 `npm ci` → `npm run test:logic`（Node 原生 `node --test`，`admin-ui` 从本次起也开启） → `npm run build`。流水线不启动 DM8 / Redis / RabbitMQ，因此只覆盖编译与纯逻辑/架构测试。

`.github/workflows/e2e-self-hosted.yml` 补充严格端到端冒烟：`workflow_dispatch` 手动触发，运行在 `[self-hosted, windows]`，复用 runner 上常驻的 10 个服务与中间件（`rebuild=true` 时先 `mvn -DskipTests package` 并重启），随后等待全部健康、执行 `backend/scripts/e2e-nightly.ps1 -Strict` 并上传 `backend/logs/e2e-nightly-*.log` artifact。需要在仓库配置 self-hosted Windows runner 与 `MALL_ADMIN_PASSWORD` secret；对账渠道/账单日可在触发时覆盖。

## 12. 重要接口分组

后端当前有 27 个对外 Controller（user-bff 5、admin-bff 6、order-service 4、payment-service 6、refund-service 6）与 6 个内部契约 Controller，主要前缀如下：

| 前缀 | 归属 | 功能 |
|---|---|---|
| `/api/auth` | user | 登录、注册、刷新、退出、密码 |
| `/api/product` | user | 商城商品 |
| `/api/cart` | user | 购物车 |
| `/api/checkout` | order | 结算、下单（需 `Idempotency-Key`）、支付入口 |
| `/api/order` / `/api/order-info` | order | 订单、履约、查询 |
| `/api/refund-applies` / `/api/refund-info` | refund | 退款申请/退款查询 |
| `/api/wx-pay/refunds/notify` | payment | 微信退款通知（支付服务统一收口验签） |
| `/api/wx-pay/query-refund/**` | refund | 退款查询 |
| `/api/ali-pay/trade/fastpay/refund/**` | refund | 支付宝退款查询 |
| `/api/order/{orderNo}/cancel` | refund | 已支付订单取消/退款编排 |
| `/api/wx-pay` | payment | 微信支付 V3 |
| `/api/wx-pay-v2` | payment | 微信支付 V2 |
| `/api/ali-pay` | payment | 支付宝 |
| `/api/payment-app` | payment | 支付应用 |
| `/api/payment-channel` | payment | 支付渠道配置 |
| `/api/payment-config` | payment | 支付配置缓存 |
| `/api/regions` | user | 行政区划 |
| `/api/user/address` | user | 用户地址 |
| `/api/admin/order` | order | 管理端订单/发货/线下收款 |
| `/api/admin/products` | admin | 管理端商品库存 |
| `/api/admin/stock` | admin | 库存流水/Excel 导入 |
| `/api/admin/refund` | refund | 管理端退款 |
| `/api/admin/users` | admin | 用户管理 |
| `/api/admin/users/{userId}/sessions` | admin | 在线会话查询/按设备下线 |
| `/api/admin/password-reset-requests` | admin | 密码重置申请 |
| `/api/reconciliation` | bill | 对账 |

非用户非商品领域实现仍由两个 BFF 共用 `mall-core`；用户领域与购物车实现独立在 `mall-user-service`，商品与库存领域实现独立在 `mall-product-service`，订单与物流实现独立在 `mall-order-service`，支付实现独立在 `mall-payment-service`，退款实现独立在 `mall-refund-service`，账单核对实现独立在 `mall-bill-service`。BFF/订单通过 `mall-core` 中的远程适配器调用，退款侧通过 `mall-api-order` / `mall-api-payment` / `mall-api-product` 契约远程访问，账单侧通过 `mall-api-payment` / `mall-api-refund` 契约读取平台账本；公开 `/api/**` 路由不变。全部渠道支付与退款 Webhook（`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`、`/api/yungouos-pay/refund/notify`、`/api/wx-pay/refunds/notify`）统一由支付服务收口，验签解析后写 Outbox 发布 `REFUND_CHANNEL_NOTIFIED` 事件，退款服务消费后回写 `t_refund_*`；退款申请、退款查询与订单取消仍经网关直连退款服务。BFF 不持有独立写权限。

详细路由和代码位置见 [15. 代码导览](#15-代码导览)。

## 13. 文档索引

- [AGENTS.md](AGENTS.md)：编码规范、领域不变量、测试与 DoD。
- 本 README 第 15 章 [代码导览](#15-代码导览)：系统架构、领域模型、数据表、交易链路、MQ、接口与前端导览（架构文档已并入本 README）。
- [backend/docs/DAMENG_DM8_OPERATIONS.md](backend/docs/DAMENG_DM8_OPERATIONS.md)：DM8 部署和初始化。
- [backend/docs/RABBITMQ_OPERATIONS.md](backend/docs/RABBITMQ_OPERATIONS.md)：RabbitMQ 拓扑、Failure Queue、Parking Lot、迁移和回滚。

## 14. 当前设计原则

这个项目将资金、库存、订单状态和消息可靠性分开治理：

```text
资金正确性：渠道查询 + 支付/退款状态机 + 冲正
库存正确性：四桶模型 + 条件 UPDATE + biz_no
并发正确性：Redisson 锁 + CAS + 唯一约束
消息可靠性：Outbox + publisher confirm + MANUAL ACK + Retry + Failure DLQ
最终一致性：DB Scheduler 独立兜底
```

修改核心交易代码前，请先阅读 [AGENTS.md](AGENTS.md) 和第 15 章 [代码导览](#15-代码导览)。

## 15. 代码导览

本章覆盖后端架构与部署拓扑、DDD 包结构、核心数据模型、订单/支付/库存/退款交易链路、RabbitMQ 与最终一致性、定时任务、账账核对、用户与认证、Controller 与前端导览、关键配置及测试基线。启动方式、环境要求和常用命令见第 10、11 章；修改规则见 [AGENTS.md](AGENTS.md)。

### 15.1 系统定位

本项目是一个强调交易正确性的电商商城系统，完整覆盖：

```text
商品
→ 购物车
→ 结算下单
→ 库存预占
→ 微信/支付宝支付
→ 发货与物流
→ 确认收货
→ 退款/退货
→ 账单对账
```

后端：

```text
Spring Boot 3.5.16
Java 21
MyBatis-Plus 3.5.18
达梦 DM8
Redis + Redisson
RabbitMQ
Spring Cloud Alibaba Nacos（服务注册 + 配置中心）
Spring Cloud OpenFeign + LoadBalancer
MinIO（可选）
```

部署拓扑（BFF + 用户域 / 商品域 / 订单域 / 支付域 / 退款域 / 账单域微服务拆分）：

```text
user-ui / admin-ui
        │  仍请求 http://localhost:8080
   mall-gateway :8080            Spring Cloud Gateway，路由 + 统一 CORS
        │
        ├── 退款申请/查询、订单取消                      ──→ mall-refund-service :8087
        ├── /api/admin/order/**                    ──→ mall-order-service  :8085
        ├── /api/reconciliation/**                 ──→ mall-bill-service   :8088
        ├── /api/admin/**                          ──→ mall-admin-bff :8082 ─┐
        ├── 支付与退款渠道回调/配置/收银台                 ──→ mall-payment-service :8086
        ├── /api/checkout/**、/api/order-info/**、/api/order/** ──→ mall-order-service :8085
        └── 其余 /api/**                          ──→ mall-user-bff  :8081 ─┤
                                                                             │
                                                  mall-core（jar 库，无独立进程）
                                                  BFF 远程适配器 + 共享配置
                                                                             │
                                     OpenFeign /internal/**（Nacos 服务发现）
        ┌──────────────┬─────────────────┬─────────────────┬──────────────────────┬──────────────────────┬──────────────────────┬──────────────────┐
mall-user-service :8083  mall-cart-service :8089  mall-product-service :8084  mall-order-service :8085  mall-payment-service :8086  mall-refund-service :8087  mall-bill-service :8088
用户领域实现 + 用户表/会话唯一写者  购物车领域实现 + 购物车表唯一写者  商品/库存领域实现 + 商品/库存表唯一写者  订单/物流领域实现 + 订单表唯一写者  支付领域实现 + 支付表唯一写者  退款领域实现 + 退款表唯一写者  账单核对实现 + 账单表唯一写者
```

#### 15.1.1 整体架构图

```mermaid
flowchart TB
    subgraph CLIENT["客户端"]
        UUI["user-ui :3000<br/>React 18 + Vite 5 + Ant Design 5"]
        AUI["admin-ui :3002<br/>React 18 + Vite 5 + Ant Design 5<br/>SheetJS + Luckysheet"]
    end

    subgraph EDGE["接入层"]
        GWY["mall-gateway :8080<br/>Spring Cloud Gateway<br/>路由 + 统一 CORS"]
    end

    subgraph BFF["BFF 层"]
        UBFF["mall-user-bff :8081<br/>用户端 Controller"]
        ABFF["mall-admin-bff :8082<br/>管理端 Controller<br/>不启动 MQ / Scheduler"]
    end

    subgraph DOMAIN["领域服务层（同实例多 schema）"]
        USVC["mall-user-service :8083<br/>用户 / 认证 / 收货地址"]
        CSVC["mall-cart-service :8089<br/>购物车 t_cart_item"]
        PSVC["mall-product-service :8084<br/>商品 / 库存四桶"]
        OSVC["mall-order-service :8085<br/>订单 / 物流 / 下单 Saga(Seata)<br/>关单 + 支付事件消费"]
        PAYSVC["mall-payment-service :8086<br/>支付单 / 成交事实 / 渠道适配"]
        RSVC["mall-refund-service :8087<br/>退款 / 防超退 / 冲正"]
        BSVC["mall-bill-service :8088<br/>账单导入 / 账账核对"]
    end

    subgraph LIBS["共享 jar 库（编译期依赖，无独立进程）"]
        COMMON["mall-common<br/>Web / 异常 / 认证上下文"]
        REMOTE["mall-remote<br/>Feign 契约 / 观测 / 日志"]
        INFRA["mall-infra<br/>分布式锁 / Outbox / MQ"]
        CORE["mall-core<br/>BFF 远程适配器 + 共享配置"]
        APIS["mall-api-*<br/>cc.ivera.api.* 内部契约"]
    end

    subgraph PLATFORM["中间件与存储"]
        DM[("达梦 DM8<br/>统一 schema.sql")]
        REDIS[("Redis + Redisson<br/>会话 / 锁 / fence 令牌")]
        MQ[("RabbitMQ<br/>业务事件 + Failure DLQ")]
        NACOS[("Nacos<br/>服务注册 + 配置中心")]
        MINIO[("MinIO（可选）<br/>商品文件存储")]
    end

    subgraph CHANNEL["外部支付渠道"]
        WX["微信支付 V2 / V3"]
        ALI["支付宝"]
    end

    UUI -->|"http://localhost:8080"| GWY
    AUI -->|"http://localhost:8080"| GWY

    GWY -->|"其余 /api/**"| UBFF
    GWY -->|"/api/admin/**"| ABFF
    GWY -->|"结算 / 订单 / 物流"| OSVC
    GWY -->|"退款申请 / 通知 / 查询"| RSVC
    GWY -->|"/api/admin/order/**"| OSVC
    GWY -->|"/api/reconciliation/**"| BSVC
    GWY -->|"支付回调 / 配置 / 收银台"| PAYSVC

    UBFF -.->|"OpenFeign /internal/**"| USVC
    UBFF -.-> CSVC
    UBFF -.-> PSVC
    UBFF -.-> OSVC
    UBFF -.-> PAYSVC
    ABFF -.-> USVC
    ABFF -.-> PSVC
    ABFF -.-> OSVC
    ABFF -.-> PAYSVC
    ABFF -.-> RSVC
    ABFF -.-> BSVC

    OSVC -.-> PSVC & CSVC & PAYSVC
    RSVC -.-> OSVC
    RSVC -.-> PSVC
    RSVC -.->|"渠道退款唯一入口"| PAYSVC
    BSVC -.-> PAYSVC
    BSVC -.-> RSVC

    USVC & CSVC & PSVC & OSVC & PAYSVC & RSVC & BSVC --> DM
    USVC & CSVC & OSVC & PAYSVC & RSVC --> REDIS
    OSVC & PAYSVC & RSVC --> MQ
    GWY & UBFF & ABFF & USVC & CSVC & PSVC & OSVC & PAYSVC & RSVC & BSVC --> NACOS
    PSVC --> MINIO

    PAYSVC -->|"下单 / 查单 / 关单 / 退款"| WX
    PAYSVC --> ALI
```

读图要点：

- 实线是外部 HTTP 入口（客户端 → 网关 → BFF / 领域服务），虚线是进程间 `OpenFeign /internal/**` 调用，全部经 Nacos 服务发现。
- 网关是唯一公网入口，按前缀分流到 BFF 或领域服务，不转发 `/internal/**`；BFF 不持有独立写权限，只做入口聚合与远程适配。
- 每张表只有一个写者：用户/购物车/商品库存/订单/支付/退款/账单分别只由对应领域服务写入。
- `mall-common`、`mall-remote`、`mall-infra`、`mall-core`、`mall-api-*` 是编译期 jar 依赖，运行时不产生独立进程，因此图中不与运行节点连线。
- 外部渠道只在支付服务适配；退款服务的渠道退款统一经 `PaymentChannelRefundApi` 交给支付服务执行。

网关只做入口收敛，不承载业务写权限，也不转发 `/internal/**`。两个 BFF 只承载各自侧 Controller；用户领域实现独立在
`mall-user-service`（`UserServiceRemoteAdapter`），购物车领域实现独立在 `mall-cart-service`
（`CartServiceRemoteAdapter`），商品与库存领域实现独立在 `mall-product-service`
（`ProductServiceRemoteAdapter`），订单与物流领域实现独立在 `mall-order-service`（`CartRemoteAdapter`、
`ProductRemoteAdapter`、`PaymentOrderRemoteAdapter` 等远程适配器），支付领域实现独立在 `mall-payment-service`
（`PaymentOrderRemoteAdapter` 等），退款领域实现独立在 `mall-refund-service`（`OrderRefundRemoteAdapter` 等），
账单核对独立在 `mall-bill-service`（`PaymentLedgerRemoteAdapter`、`RefundLedgerRemoteAdapter` 读取平台账本）。
后台任务（`@Scheduled` / `@RabbitListener`）按领域归属执行：订单关单消费、支付事件消费、超时扫描、物流模拟与下单幂等记录清理在
`mall-order-service`（并中继 `ORDER_CLOSE`、`PAYMENT_LATE_ARRIVED`），退款冲正与退款状态同步在 `mall-refund-service`
（并中继 `REFUND_SYNC`），支付事件由 `mall-payment-service` 中继（`PAYMENT_SUCCEEDED`、`DUPLICATE_PAYMENT_DETECTED`）；
`mall-user-bff` 不再执行 Outbox 中继；用户服务、商品服务、账单服务不引入 AMQP、不开启 Scheduling，支付服务配置
`spring.rabbitmq.listener.simple.auto-startup=false`（只发布不消费）。7 个领域服务在同一 DM8 实例内使用独立
schema 与账号（`MALL_USER`、`MALL_CART`、`MALL_PRODUCT`、`MALL_ORDER`、`MALL_PAYMENT`、`MALL_REFUND`、`MALL_BILL`），
`t_local_message`/`t_consumer_dedupe` 每域各一份，Seata TC 三表与 `distributed_lock` 保留在 `SYSDBA`；跨域只通过
Feign 契约访问，无跨 schema 直读。公开 `/api/**` 契约不变；回滚时恢复旧数据源配置并重启服务即可回到 `SYSDBA`，
切换窗口内写入新 schema 的数据需按单号补拷或明确丢弃。

前端：

```text
user-ui   React 18 + Vite 5 + Ant Design 5
admin-ui  React 18 + Vite 5 + Ant Design 5 + SheetJS + Luckysheet
```

核心设计目标不是“所有操作强行放进一个大事务”，而是按一致性边界拆分：

- 数据库内关键状态：本地事务 + CAS（含 fence_token 围栏 CAS）。
- 并发串行化：Redisson 分布式锁（watchdog 自动续期，leaseTime=-1；加锁生成单调递增 fence 围栏令牌）。
- 库存：四桶模型 + 条件 UPDATE + 流水 + `biz_no`。
- 跨事务消息：Transactional Outbox + publisher confirm。
- MQ 消费：MANUAL ACK + Spring Retry + Failure DLQ。
- MQ 故障后的业务收敛：DB Scheduler。
- 支付异常：渠道查询 + 重复/晚到支付冲正。

### 15.2 仓库结构

```text
mall/
├── backend/                      # Maven 聚合父工程
│   ├── mall-common/              # 共享 Web、异常、认证上下文与基础配置
│   ├── mall-api-order/           # 订单契约、状态枚举与跨进程订单模型
│   ├── mall-api-payment/         # 支付应用契约、DTO/VO 与跨进程支付模型（纯契约，无 AMQP/Redis/微信 SDK）
│   ├── mall-api-user/            # 用户应用服务接口、DTO/VO、跨进程领域模型
│   ├── mall-api-product/         # 商品/库存应用服务接口、DTO/VO、跨进程领域模型
│   ├── mall-api-refund/          # 退款账查询契约与退款账模型（纯契约，无 MQ 实现）
│   ├── mall-remote/              # 远程调用契约：Feign 信封解码、围栏令牌透传、调用观测与公共日志（jar 库）
│   ├── mall-infra/               # 分布式锁、Outbox、RabbitMQ 公共可靠性实现（jar 库）
│   ├── mall-core/                # BFF 远程适配器与共享配置（jar 库）
│   │   ├── src/main/java/cc/ivera/
│   │   │   ├── shared/
│   │   │   ├── product/          # 仅 infrastructure.remote，无商品表 Mapper/RepositoryImpl
│   │   │   ├── payment/          # 仅 infrastructure.remote，无支付表 Mapper/RepositoryImpl
│   │   │   ├── user/             # 仅 infrastructure.remote，无用户表 Mapper/RepositoryImpl
│   │   │   └── cart/             # 仅购物车 OpenFeign 远程适配，无本地购物车表访问
│   │   ├── src/main/resources/
│   │   │   ├── application-core.yml
│   │   │   └── mapper/
│   ├── mall-bill-service/        # 账单领域服务（8088），账单导入、账账核对、差异处理与数据访问
│   ├── mall-payment-service/     # 支付领域服务（8086），独立支付实现、渠道适配与数据访问
│   ├── mall-refund-service/      # 退款领域服务（8087），独立退款实现、渠道退款编排与数据访问
│   ├── mall-order-service/       # 订单领域服务（8085），订单/物流实现、Seata 下单 Saga、请求幂等与订单 MQ 消费
│   ├── mall-product-service/     # 商品/库存领域服务（8084），独立商品实现与数据访问
│   ├── mall-user-service/        # 用户领域服务（8083），独立用户实现及数据访问
│   ├── mall-cart-service/        # 购物车领域服务（8089），独立购物车实现及数据访问
│   ├── mall-user-bff/            # 用户端 BFF（8081），承载用户/商品/购物车入口
│   ├── mall-admin-bff/           # 管理端 BFF（8082），不启动 MQ/定时任务
│   ├── mall-gateway/             # 网关（8080）
│   ├── docs/
│   ├── env/
│   │   ├── docker-compose.yml
│   │   ├── nacos/plugins/        # Nacos 达梦 Mapper 插件 + DM8 JDBC 驱动（容器 /home/nacos/plugins）
│   │   ├── nacos/schema/nacos-schema.sql  # Nacos 配置库表（DB 模式，不参与业务初始化）
│   │   └── sql/dm8/schema.sql    # 业务表唯一权威脚本
│   └── nacos/
│       ├── config/               # 需发布到 Nacos 的 Data ID 源文件
│       └── dm-plugin/            # Nacos 达梦数据源 Mapper 插件（独立 Maven 工程）
├── user-ui/
├── admin-ui/
├── AGENTS.md
└── README.md
```

### 15.3 DDD 包结构

后端按 8 个限界上下文拆分，每个上下文统一使用：

```text
cc.ivera.<context>/
├── interfaces/
│   ├── Controller          # 物理位置在所属 BFF 或领域服务模块，包名保持 cc.ivera.<context>.interfaces
│   ├── mq/Consumer
│   └── job/Scheduler
├── application/
│   ├── dto / vo          # 请求/响应契约与跨上下文 DTO，禁止放回 interfaces
│   ├── 应用服务接口
│   └── impl/
├── domain/
│   ├── model
│   ├── enums
│   ├── policy
│   ├── repository
│   └── gateway
└── infrastructure/
    ├── persistence/
    │   ├── po
    │   ├── mapper
    │   ├── converter
    │   └── repository
    ├── mq / config
    ├── redis
    ├── gateway
    └── 外部渠道/存储适配
```

各可运行进程的启动类统一放在 `cc.ivera` 根包（如 `cc.ivera.OrderServiceApplication`、`cc.ivera.UserBffApplication`），不再占用独立子包；上下文专属的 Token/密码摘要/登录守卫/Token 版本号以 `user.domain.gateway` 端口声明，分别由 `user.infrastructure.security` 与 `user.infrastructure.redis` 实现；微信支付渠道调用以 `payment.domain.gateway.WxPayChannelGateway` 端口声明，由 `payment.infrastructure.gateway.WxPayChannelGatewayImpl` 组合 HTTP 客户端、通知解密与商户私钥加载实现。`application` 层只依赖上述 `domain.gateway` 端口，不直接引用 `infrastructure` 实现类。

#### 15.3.1 上下文职责

| 上下文 | 主要职责 |
|---|---|
| `shared` | 公共响应/异常、认证基础设施、分布式锁、Outbox、RabbitMQ 公共可靠性配置 |
| `product` | 商品、库存四桶、库存预占、库存流水、Excel 库存导入、文件存储；实现在 `mall-product-service` |
| `order` | 结算、订单、订单明细、关单、发货、物流、确认收货 |
| `payment` | 支付单、支付记录、成交事实、微信 V2/V3、支付宝、支付渠道/应用配置；实现在 `mall-payment-service` |
| `refund` | 退款申请、退款单/明细、RefundPolicy、防超退、渠道退款与退款状态同步；实现在 `mall-refund-service` |
| `user` | 用户、认证、登录保护、密码重置、收货地址、行政区划 |
| `cart` | 购物车（`t_cart_item`，由 `mall-cart-service` 持久化，userId + productId 唯一） |
| `bill` | 微信交易账单 XLSX 解析、导入、支付/退款对账、差异处理；实现在 `mall-bill-service` |

#### 15.3.2 依赖方向

约束：

```text
interfaces → application → domain
                    ↑
infrastructure ─────┘
```

跨上下文协作只允许：

- 调用 `cc.ivera.api.<context>` 下的内部契约（如 `ProductQueryApi`、`OrderRefundQuotaApi`、`PaymentOrderQueryApi`）；或
- 引用对方 application 服务接口；或
- 引用对方 domain model / gateway 端口。

上下文内部的 `application` 层只依赖 `domain` 端口，不直接 import `infrastructure` 实现：用户域的 `TokenPort` / `PasswordHashPort` / `LoginGuardPort` / `TokenVersionPort` 由 `user.infrastructure.security` 与 `user.infrastructure.redis` 实现，支付域的 `WxPayChannelGateway` 由 `payment.infrastructure.gateway` 实现。

内部契约约定：

- 契约接口放 `cc.ivera.api.<context>`，返回值沿用对方 domain model，不做二次转换。
- 进程内实现放提供方 `infrastructure.gateway.*InternalApiAdapter`，只委托本上下文仓储，不附加业务规则；跨进程时代替为 BFF 侧 `infrastructure.remote.*RemoteAdapter`，契约与包名不变。
- 禁止跨上下文依赖对方 `domain.repository`：表的写入权限只属于拥有方。
- 跨上下文 DTO 放提供方 `application.dto`，不得放 `interfaces` 层。

以上规则由人工与代码评审配合 ArchUnit 自动化守护：`order / payment / bill / product / user / cart / refund` 七个领域服务各有 `*DomainArchitectureTest`，每条同时断言 domain 不依赖 Spring/MyBatis-Plus/外层四层，与 application 不依赖 interfaces 或 infrastructure.persistence.po；`mall-infra` 为共享库不适用该规则。

禁止：

```text
order → product.infrastructure.mapper
bill  → payment.infrastructure.po
refund → order.infrastructure.*
payment → refund.*
```

PO 属于数据库适配层，不是跨领域数据契约。

### 15.4 核心数据模型

统一脚本 `backend/env/sql/dm8/schema.sql` 当前创建 46 张表。存量库升级优惠券提醒功能时，需按该脚本补建 `t_coupon_notification`、唯一键与索引，再重启 `mall-order-service`。

| 表 | 说明 |
|---|---|
| `t_product_spu` | 商品 SPU（标准产品单元、单/多规格模式、价格区间与默认 SKU） |
| `t_product_spu_attr` | SPU 基础展示属性（品牌/参数键值，不拆分库存） |
| `t_product_spec_group` | SPU 销售规格组（如版本、有效期，最多 3 组） |
| `t_product_spec_value` | SPU 销售规格值（组内唯一） |
| `t_product` | 商品 SKU 物理表（归属 `spu_id`、`spec_key` 唯一组合、价格与四桶库存） |
| `t_order_info` | 主订单、legacy 状态与多维状态 |
| `t_order_item` | 订单明细和商品/SKU 规格快照（含 `spu_id`、`sku_spec_text`） |
| `t_coupon_notification` | 优惠券到期站内消息，`user_coupon_id` 唯一并记录未读/已读状态 |
| `t_payment_order` | 本地支付尝试单 |
| `t_payment_deal` | 支付成交事实，`order_no` / `payment_no` 双唯一，订单 1 笔有效成交的最终权威 |
| `t_payment_info` | 渠道成交支付记录 |
| `t_payment_channel` | 支付渠道配置（Stripe / Apple Pay / Google Pay / PayPal 主推及已废弃的 YunGouOS / 直连渠道，含 `deprecated`、`stripe_*`、`paypal_*`、`yungouos_*`） |
| `t_payment_app` | 渠道下应用配置 |
| `t_inventory_reservation` | 订单库存预占记录（按订单号 + 商品唯一，预占先于落单，`order_item_id` 可空） |
| `t_inventory_transaction` | 库存四桶变化流水 |
| `t_order_shipment` | 发货与物流记录 |
| `t_refund_order` | 退款业务单 |
| `t_refund_item` | 退款明细 |
| `t_refund_info` | 渠道退款记录 |
| `t_stock_import` | Excel 库存导入记录 |
| `t_bill_import` | 对账导入批次 |
| `t_bill_record` | 渠道账单流水（含 `currency` / `fee_amount`） |
| `t_bill_reconcile_discrepancy` | 交易账对账差异 |
| `t_payout` | 渠道资金结算账单（Payout 净额与手续费） |
| `t_payout_reconcile_discrepancy` | 资金/结算账差异 |
| `t_local_message` | Transactional Outbox |
| `t_consumer_dedupe` | 跨上下文消费去重，`consumer + event_id` 唯一 |
| `t_user` | 用户 |
| `t_password_reset_request` | 密码重置申请 |
| `t_region` | 三级行政区划 |
| `t_shipping_address` | 用户收货地址 |
| `t_cart_item` | 购物车条目，`user_id + product_id` 唯一 |

### 15.5 订单与支付模型

#### 15.5.1 单据关系

```mermaid
flowchart LR
    O["t_order_info<br/>业务订单"]
    I["t_order_item<br/>订单明细"]
    R["t_inventory_reservation<br/>库存预占"]
    P["t_payment_order<br/>支付尝试"]
    D["t_payment_deal<br/>成交事实"]
    PI["t_payment_info<br/>渠道成交记录"]

    O -->|"1:N"| I
    O -->|"1:1"| D
    O -->|"1:N"| P
    O -->|"1:N"| PI
    O -->|"1:N 明细预占"| R
```

一个业务订单允许多个支付尝试，但 `t_payment_deal` 只允许一笔有效成交，由 `order_no` 与 `payment_no` 双唯一键兜底。

#### 15.5.2 支付尝试规则

`t_payment_order` 用于描述“尝试支付”，和最终 `t_payment_info` 区分：

```text
CREATED → PAYING → SUCCESS
                  ↘ CLOSED
```

规则：

- 同订单可有多次支付尝试。
- 同渠道优先复用活跃支付单。
- 跨渠道可各自存在支付尝试。
- 支付单 CAS `SUCCESS` 仍是渠道成交的第一道幂等，随后写入 `t_payment_deal` 作为订单级成交事实。
- 渠道交易号在 `(channel, channel_order_no)` 上唯一且只在成交时写入：统一支付成功入口先按渠道交易号判重，命中即幂等返回，避免后续活跃支付尝试重复写入同一交易号触发唯一约束。
- `t_payment_deal.order_no` 唯一：同一订单只有首笔写入成交事实的支付尝试获胜。
- 首笔成功后关闭其它活跃支付尝试。
- 已成交订单再次收到另一笔真实支付：写入成交事实冲突 → 发 `DUPLICATE_PAYMENT_DETECTED` 事件，由退款侧冲正。
- 已关闭/取消订单收到晚到支付：订单侧不推进，发 `PAYMENT_LATE_ARRIVED` 事件，由退款侧冲正。

支付发起与成交全流程：

```mermaid
flowchart TD
    A["用户发起支付<br/>/api/wx-pay-v2、/api/ali-pay"] --> B["mall-payment-service<br/>创建或复用 t_payment_order"]
    B --> C["CREATED → PAYING<br/>返回渠道支付参数"]
    C --> D{"成交入口"}
    D --> D1["渠道异步回调"]
    D --> D2["用户主动查单"]
    D --> D3["管理端渠道查单"]
    D --> D4["超时关单前渠道反查"]
    D1 --> E["PaymentSuccessService"]
    D2 --> E
    D3 --> E
    D4 --> E
    E --> F["支付单 CAS → SUCCESS"]
    F --> G["插入 t_payment_deal<br/>order_no / payment_no 双唯一"]
    G -->|"首笔成交"| H["关闭其它活跃支付尝试"]
    H --> I["发 PAYMENT_SUCCEEDED"]
    G -->|"order_no 冲突"| J["发 DUPLICATE_PAYMENT_DETECTED"]
    I --> K["订单侧消费：去重 → 订单 CAS NOTPAY → SUCCESS"]
    K --> L["afterCommit：LOCKED → COMMITTED<br/>库存桶数量不变"]
    K -->|"订单已关闭/取消"| M["发 PAYMENT_LATE_ARRIVED"]
    J --> N["退款侧冲正，不改库存"]
    M --> N
```

#### 15.5.3 支付成功统一入口

关键组件：

```text
payment.application.PaymentSuccessService
```

多种触发源最终汇入统一支付成功逻辑：

```mermaid
flowchart TD
    A["微信/支付宝回调"]
    B["用户主动查单"]
    C["管理端渠道查单"]
    D["超时关单前渠道反查"]

    A --> E["PaymentSuccessService"]
    B --> E
    C --> E
    D --> E

    E --> F["定位渠道支付尝试"]
    F --> G["支付单 CAS → SUCCESS"]
    G --> H["插入 t_payment_deal 成交事实"]
    H -->|"成功"| I["关闭其它活跃支付尝试<br/>发 PAYMENT_SUCCEEDED"]
    H -->|"order_no 冲突"| J["发 DUPLICATE_PAYMENT_DETECTED"]
```

支付服务只负责“渠道成交 + 成交事实 + 发事件”，**不再直接改订单状态**。订单状态由订单侧消费 `PAYMENT_SUCCEEDED` 后 CAS `NOTPAY → SUCCESS` 推进；订单已关闭则转为 `PAYMENT_LATE_ARRIVED` 交退款侧冲正。关单路径在关闭前必须先查 `t_payment_deal`，已成交则改为标记支付，避免“已收款却本地关单”。

### 15.6 库存模型

#### 15.6.1 四桶恒等式

```text
available_stock + locked_stock + sold_stock + lost_stock = 入库总量
```

| 桶 | 含义 |
|---|---|
| `available_stock` | 可售库存 |
| `locked_stock` | 已被订单占用但尚未最终结转 |
| `sold_stock` | 用户已确认收货的已售库存 |
| `lost_stock` | 不回仓、不可再次销售的货损库存 |

#### 15.6.2 订单库存流转

```mermaid
flowchart LR
    A["available"] -->|"下单预占"| B["locked"]
    B -->|"确认收货"| C["sold"]
    B -->|"超时关单/取消"| A
    B -->|"已发货退款 管理员判定丢失"| D["lost"]
    B -->|"已发货退款 管理员确认全部回收"| A
    C -->|"仅退款 已收货"| D
    C -->|"退货签收后"| A
```

支付成功本身不做 `locked → sold`：

```text
InventoryReservation: LOCKED → COMMITTED
库存桶数量：不变
```

这样在“已支付但未收货”阶段仍可清晰区分货权状态。

#### 15.6.3 防超卖

核心 SQL 思路：

```sql
UPDATE t_product
SET available_stock = available_stock - ?,
    locked_stock = locked_stock + ?
WHERE id = ?
  AND available_stock >= ?
```

受影响行数为 0 即库存不足，整个下单事务失败。

#### 15.6.4 库存幂等

库存业务动作同时依赖：

```text
业务状态闸门
→ reservation 状态 CAS
→ 数量条件 UPDATE
→ t_inventory_transaction.biz_no 唯一约束
```

典型 `biz_no`：

```text
ORDER_RESERVE:<orderNo>:<itemId>
ORDER_COMMIT:<orderNo>:<itemId>
ORDER_RELEASE:<orderNo>:<itemId>
ORDER_SOLD:<orderNo>:<itemId>
REFUND_RESTOCK:<refundNo>:<itemId>
REFUND_LOST:<refundNo>:<itemId>
```

库存动作全流程（预占 → 结转 → 回补/货损）：

```mermaid
flowchart TD
    subgraph 幂等闸门
        G1["业务状态闸门"] --> G2["reservation 状态 CAS"]
        G2 --> G3["数量条件 UPDATE<br/>各桶数量不为负"]
        G3 --> G4["t_inventory_transaction.biz_no 唯一"]
    end

    A["下单 CheckoutTxService"] --> A1["reserveForOrder<br/>available → locked<br/>biz_no=ORDER_RESERVE:orderNo:itemId"]
    A1 --> A2{"available 是否足够"}
    A2 -->|"不足"| A3["整个下单事务失败<br/>不生成有效订单"]
    A2 -->|"足够"| A4["订单落库 + Outbox"]
    A4 --> A5{"本地事务结果"}
    A5 -->|"回滚"| A6["afterCompletion 补偿释放<br/>locked → available"]
    A5 -->|"提交"| B

    B["支付成功 PAYMENT_SUCCEEDED"] --> B1["reservation LOCKED → COMMITTED<br/>库存桶数量不变"]
    B1 --> C["订单待发货 / 已发货"]

    C --> C1["确认收货"]
    C1 --> C2["locked → sold<br/>ORDER_SOLD"]

    C --> C3["超时关单 / 取消"]
    C3 --> C4["locked → available<br/>ORDER_RELEASE"]

    C --> D{"退款受理场景"}
    D -->|"未发货取消"| D2["locked → available"]
    D -->|"SHIPPED + REFUND_ONLY，判定 LOST"| D3["locked → lost"]
    D -->|"SHIPPED + REFUND_ONLY，判定 RECOVERED"| D4["locked → available"]
    D -->|"已收货 REFUND_ONLY"| D5["sold → lost"]
    D -->|"RETURN_AND_REFUND，签收/质检后"| D6["sold → available"]
    D -->|"差价 / 重复支付 / 晚到支付"| D7["不动库存"]

    E["Excel 导入确认入库"] --> E1["每行库存调整<br/>写 MANUAL_ADJUST 流水"]

    G4 -.-> A1
    G4 -.-> B1
    G4 -.-> C2
    G4 -.-> C4
    G4 -.-> D2
```

任何一次库存变更都必须同时满足四桶恒等式（`available + locked + sold + lost = 入库总量`）与 `biz_no` 幂等；
库存不足时下单整体失败，不允许先生成有效订单再补偿扣库存。退款成功不等于库存回补，是否回补由货物是否实际回仓决定。

#### 15.6.5 商品服务远程边界（P3）

商品与库存实现位于 `mall-product-service`，BFF 与订单通过 `mall-core` 的
`ProductServiceRemoteAdapter`，退款服务通过自有 `RefundInventoryRemoteAdapter`，统一调用 `/internal/product/**`；购物车位于
`mall-cart-service`，通过其自有的 `ProductQueryRemoteAdapter` 只读调用 `/internal/product/query/**`：

- 商品表、库存预占表与库存流水表只由商品服务写入；`mall-core` 不再持有 `ProductMapper` / `Inventory*Mapper`。
- `InventoryService` 不依赖订单实体：确认收货结转由调用方传入 `OrderItemStockLine` 明细快照。
- 退款回补/货损核销的前置 `order_item.restocked_qty` 守卫在退款调用方执行
  （`OrderRefundQuotaApi.addRestockedQty`），与退款本地事务同库提交；商品服务只执行库存条件 UPDATE 与流水幂等。
- 下单远程预占成功后，若本地事务回滚，`CheckoutServiceImpl` 通过 `TransactionSynchronization.afterCompletion`
  补偿释放预占，避免库存长期滞留 locked 桶。
- 管理端批量调库存只发起一次 Feign（`/internal/product/stock/batch-adjust`），由商品服务逐条独立事务执行：
  成功项写 `MANUAL_ADJUST` 流水，失败项写 `FAILED` 流水，单条失败不影响其余明细。
- 购物车勾选查询与清空各由单条 SQL 完成（`selected` 为 NULL 视为已勾选），列表只批量取一次商品快照。

#### 15.6.6 支付服务远程边界（P4b）

支付实现（支付单、成交事实、微信/支付宝渠道、渠道与应用配置）独立在 `mall-payment-service`，两个 BFF 不再经
`mall-core` 持有支付远程适配器（支付与退款路由经网关直连领域服务），账单服务通过自有
`cc.ivera.bill.infrastructure.remote.PaymentLedgerRemoteAdapter`，订单服务通过自有
`cc.ivera.order.infrastructure.remote.Payment*RemoteAdapter`，退款服务通过自有
`PaymentOrderRemoteAdapter` / `PaymentChannelRefundRemoteAdapter`，统一调用 `/internal/payment/**`；支付服务反向通过
`OrderServiceRemoteAdapter` 调用 `/internal/order/**`：

- `t_payment_order`、`t_payment_info`、`t_payment_deal`、`t_payment_app`、`t_payment_channel` 只由支付服务写入。
- 支付回调、支付配置、收银台渠道下单路由经网关直连支付服务；退款申请、退款通知与退款查询由退款服务提供，避免 payment → refund 反向依赖。
- 支付服务不依赖 `mall-core`，也不引入退款上下文；渠道退款唯一入口仍是 `PaymentChannelRefundApi`，只是由本地适配器换为远程适配器。
- 支付服务不消费 MQ，但按领域中继自己产生的支付事件 Outbox（`PAYMENT_SUCCEEDED`、`DUPLICATE_PAYMENT_DETECTED`）；`mall-user-bff` 不再执行 Outbox 中继。

#### 15.6.7 服务注册与 Feign 远程调用

九个可运行进程全部接入 Nacos：`spring.cloud.nacos.discovery` 注册自身，`spring.config.import: optional:nacos:<应用名>.yaml` 拉取集中配置。进程间内部调用统一由 `cc.ivera.infra.feign.InternalFeignConfiguration` 提供公共能力：

- `ErrorDecoder` 把非 2xx 的 `R` 信封解析为 `BizException`，保留原 `ErrorCode`；无法解析时回落 `SYSTEM_ERROR`。
- `GlobalExceptionHandler` 对外部 `/api/**` 仍返回 HTTP 200 + body `code`；对内部 `/internal/**` 的系统异常（`code >= 500`）改用 HTTP 500，使 `ErrorDecoder`、`feign-micrometer` 与 Zipkin 能够正确识别 RPC 失败。
- `mall-infra` 引入 `io.github.openfeign:feign-hc5`，内部 Feign 调用使用 Apache HttpClient 5 连接池，不再退化为 JDK `HttpURLConnection`。
- 客户端声明为 `@FeignClient(name = "mall-xxx-service", url = "${x.service.base-url:}")`：`url` 默认空，走 Nacos 服务发现 + LoadBalancer；需要离线直连时用 `USER_SERVICE_BASE_URL` 等环境变量填入 base-url。
- 超时统一走 `spring.cloud.openfeign.client.config.default`（3000/10000ms），并按服务名覆盖商品服务读超时 30000ms。
- 网关路由统一为 `lb://mall-xxx-service`，可用 `MALL_*_URI` 覆盖；`NACOS_ENABLED=false` 时注册与配置导入同时关闭，此时必须提供 Feign base-url 与网关直连 URI。
- 微信 / 支付宝渠道客户端仍使用各自 SDK 或独立 HTTP 客户端，不经过 Feign。微信通知验签支撑类（`WxPayNotifyHandler`、`WechatPay2ValidatorForRequest`、`WxPayPrivateKeyUtil`）位于 `mall-infra`，微信 SDK 在 `mall-infra` 中声明为 optional，只有 `mall-payment-service` 显式引入；缺少 SDK 的进程通过 `@ConditionalOnClass` 跳过该组件。
- `mall-api-order` / `mall-api-payment` / `mall-api-refund` 只保留契约、DTO/VO 与领域模型，不引入 AMQP、Redis 或微信 SDK；`mall-common` 的 MyBatis-Plus 依赖标记为 optional，不再向契约模块传递持久层依赖。`PayStatus` 作为订单/支付共用的共享内核枚举位于 `mall-common` 的 `cc.ivera.shared.domain.enums`。
- 模块依赖治理：`mall-gateway` 继承根 `mall-backend` 父 POM，不再重复声明版本与编译插件；`mall-payment-service` 不再声明 Apache POI（账单解析只在 `mall-bill-service`）；`mall-user-service` 不声明 OpenFeign / LoadBalancer，启动类也不再 `@EnableFeignClients`，只有实际发起内部调用的进程启用 Feign。

### 15.7 事务边界说明

这一点对理解代码很重要。

高频链路避免在本地数据库事务中等待可预读的远程数据或慢 I/O：`CheckoutTxService.prepare` 在事务前加载购物车、支付配置、商品快照与收货地址，短事务内只写订单、明细和延迟关单 Outbox；支付成功回调复用事务前加载的 `OrderInfo`，支付单 CAS、成交事实、支付信息与 Outbox 仍在同一本地事务中；退款单创建/修改在事务前预读订单与支付单，响应 `detail` 组装在事务外执行，受理、退货签收与重试的渠道退款也在本地事务外发起，但仍处于原退款分布式锁内，冻结可退额度、`restocked_qty` 守卫及库存结转顺序不变。账单对账先在事务外拉取平台账本并完成双向比对，再用短事务保存差异和更新批次。库存 Excel 导入的文件上传不占用数据库事务，创建失败时删除已插入记录，MinIO bucket 在启动时初始化一次。

#### 15.7.1 下单

`CheckoutServiceImpl` 只做幂等编排：校验 `Idempotency-Key` → Redis 锁 + `t_order_request` 状态机 → 调用 `CheckoutSagaService`。
`CheckoutSagaService` 生成 `orderNo`，先只读构建结算上下文（购物车、商品快照、支付配置、收货地址），
再以它作为业务键驱动 Seata Saga 状态机 `order-checkout`
（定义见 `mall-order-service/src/main/resources/statelang/order-checkout.json`）：

```text
ReserveInventory  商品服务 reserveForOrder：available → locked                     ──补偿──▶ ReleaseInventory
CreateOrder       本地事务：按结算上下文写 t_order_info / t_order_item + 延迟关单 Outbox  ──补偿──▶ CancelOrder
ClearCart         清理购物车已选项
```

预占先于落单：库存不足时第一步直接失败，不会写入 `t_order_info` / `t_local_message`，
符合“库存不足必须让整个下单事务失败，不允许先生成有效订单后再补偿扣库存”。
任一步失败由状态机反向补偿；补偿完成后接口返回业务失败，幂等记录置 `FAILED` 可重试。三个正向动作都可重放：
库存预占以 `uk_reservation_order_product(order_no, product_id)` 为幂等闸门（预占早于落单，`order_item_id` 允许为空），
同 `orderNo` 已落单时直接返回既有上下文，关单为条件 UPDATE（只关闭 `WAIT_PAY + UNPAID` 订单），
因此重复执行不会产生第二张订单、第二份预占或误关已支付订单。
已建单但响应装配失败时（`OrderCreatedException`）幂等记录直接推进 `SUCCESS` 而非 `FAILED`，同 key 重试不会再建一单；
幂等记录回写失败重试一次并告警，记录停留在 `PROCESSING` 时同 key 重试只会被拒绝，不会重复落单。
用户端购物车按“结算意图指纹”（支付方式/地址/券/已选商品数量）把幂等键存入 `sessionStorage`，同一意图重试复用、成功后清理，
避免响应丢失后再次点击生成新键；存储被禁用或读取抛 `SecurityError` 时降级为页面内存，不阻断下单。

下单主流程：

```mermaid
flowchart TD
    A["POST /api/checkout/orders<br/>Idempotency-Key 必填"] --> B["网关 /api/checkout/** → mall-order-service"]
    B --> C["CheckoutServiceImpl 校验幂等键"]
    C --> D{"t_order_request<br/>同键请求判定"}
    D -->|"同键同请求"| D1["回放首次结果"]
    D -->|"同键不同请求"| D2["拒绝：幂等冲突"]
    D -->|"FAILED 可重试 / 首次"| E["CheckoutSagaService<br/>生成 orderNo<br/>engine.start(order-checkout, businessKey=orderNo)"]
    E --> F["ReserveInventory<br/>商品服务 reserveForOrder：available → locked"]
    F --> G["CreateOrder<br/>CheckoutTxService.createOrder：写 t_order_info / t_order_item / Outbox"]
    G --> H["ClearCart<br/>清理购物车已选项"]
    H --> I["状态机 SUCCEEDED<br/>回读详情；失败仍按已建单置 SUCCESS"]
    F -->|"失败"| X["预占事务回滚<br/>不落单，无需补偿"]
    G -->|"失败"| Y["补偿 CancelOrder → ReleaseInventory"]
    H -->|"失败"| Y
    X --> Z["返回业务失败，幂等记录 FAILED 可重试"]
    Y --> Z
```

#### 15.7.2 下单 Saga（Seata）

```text
POST /api/checkout/orders（Idempotency-Key 必填）
  → OrderIdempotencyService：同键同请求回放 / 同键不同请求拒绝 / FAILED 可重试
  → CheckoutSagaService：生成 orderNo，只读构建结算上下文，作为 Saga businessKey
  → StateMachineEngine.startWithBusinessKey("order-checkout", null, orderNo, {"checkout": ...})
      ReserveInventory [远程：商品服务 reserveForOrder]             ──补偿──▶ ReleaseInventory
      CreateOrder      [本地事务：落单 + 明细 + 延迟关单 Outbox]   ──补偿──▶ CancelOrder
      ClearCart        [远程：购物车清空已选项]
  → SUCCEEDED：回读订单详情返回；失败：反向补偿完成后抛 BizException
```

状态机定义持久化在 `seata_state_machine_def`，实例与状态明细持久化在 `seata_state_machine_inst` / `seata_state_inst`；
引擎复用订单服务主数据源（DM8），`enableAsync=false` 表示接口在状态机返回后同步读取结果。Seata Server（TC）的配置中心与注册中心
都是 Nacos：TC 通过 `config.type=nacos` 读取 Data ID `seataServer.properties`（group `SEATA_GROUP`，仓库镜像
`backend/nacos/config/seataServer.properties`），通过 `registry.type=nacos` 以服务名 `seata-server`、集群 `default`
注册；订单服务用 `seata.registry.type=nacos` 发现 TC，并用 `seata.service.vgroup-mapping.mall_tx_group=default` 映射集群，
不再使用 `SEATA_SERVER_ADDR` 直连地址（2.6.0 镜像不含 Web 控制台，端口 `8091`）。TC 以 **DB 存储模式**运行
（`store.mode=db`，`store.db.dbType=dm`；键名必须是 Seata 2.x 的 camelCase），元数据落在 DM8 的
`global_table` / `branch_table` / `lock_table` / `distributed_lock`；由于 `sagaBranchRegisterEnable=false`，
下单 Saga 只做客户端补偿、不向 TC 注册分支，这四张表主要用于满足 TC 启动与全局事务存储要求。`t_order_request` 的过期记录由
`OrderRequestCleanupScheduler` 按 `order.request.clean-scan-ms` 清理，与交易状态推进无关。

#### 15.7.3 订单状态成功/关闭后的库存终态

`OrderInfoServiceImpl.updateStatusByOrderNoIfStatus` 在订单 CAS 成功后注册：
（该方法整体运行在 `order:status:<orderNo>` 锁内，MQ 消费者、超时扫描、强制关单与内部 `closeIfNotPay` 共用同一临界区，围栏令牌随锁写入。）

```text
SUCCESS → commitReservationAfterCommit(orderNo)
CLOSED/CANCEL → releaseReservationAfterCommit(orderNo)
```

即：

```text
订单状态事务先提交
→ TransactionSynchronization.afterCommit
→ 调用 InventoryService 完成库存 reservation 终态
```

因此这里是**提交后衔接的幂等最终一致性动作，不是同一个数据库事务**。文档和新代码都不应把它描述成“订单状态与库存终态原子提交”。

如果后续修改这段逻辑，需要同时考虑 afterCommit 失败后的恢复策略，不能只依靠事务回滚幻想跨事务原子性。

#### 15.7.4 Redis 分布式锁与 fence 围栏

统一入口是 `mall-infra` 的 `DistributedLockTemplate.execute(lockKey, waitTimeMillis, supplier)`，实现为
`cc.ivera.shared.infrastructure.lock.RedissonDistributedLockTemplate`。锁只负责把临界区串行化，最终一致性仍由
fence 围栏 CAS、`biz_no` 幂等与数据库唯一键兜底。

同时提供声明式用法：在方法上标注 `@cc.ivera.shared.domain.lock.DistributedLock(key = "'payment:order:' + #orderNo")`，
由 `cc.ivera.shared.infrastructure.lock.DistributedLockConfiguration` 注册的 `DistributedLockInterceptor` 复用同一模板加锁
（使用 `StaticMethodMatcherPointcut` 直接匹配方法注解，不经过 AspectJ 表达式解析）。`key` 支持 SpEL（参数名与 `#p0/#a0`），
`waitTimeMillis` 默认 3000，`holdWarnMillis` 默认 5000（持有超过该值记录 WARN，`<= 0` 关闭）；拦截器优先级高于事务通知，
保证事务在锁持有期间开始并提交。注解方式与编程式入口共享 watchdog 与围栏令牌语义。
启动期由 `DistributedLockAnnotationValidator` 校验每个注解方法确实会被代理，出现「当前进程无 `DistributedLockTemplate`、
方法为 static/private/final、所在 Bean 未被 AOP 代理」任一情况直接启动失败，避免注解在、锁不在。
`RedissonClient` 统一由 `redisson-spring-boot-starter` 自动配置（读取 `spring.data.redis.*`，自动处理空密码与超时）；
`mall-core` 不再自定义 `RedissonConfig`，避免覆盖 starter 的连接与超时语义。

锁上下文由 `cc.ivera.shared.domain.lock.LockContext` 的线程栈承载：记录 `lockKey`、围栏令牌、加锁时刻与状态，
`FenceTokenHolder` 退化为门面（`get()` 语义不变）。嵌套加锁时取栈顶令牌——围栏令牌由 Redis 全局自增生成，
内层一定更大，因此栈顶即嵌套期间最大值且单调不减；仅最外层释放时清理 ThreadLocal，内层退出不会让外层丢令牌或回退。
不同锁键交叉嵌套仍有争锁等待超时风险，应尽量保持单一入口加锁。

锁审计由 `LockAuditRecorder` 端口 + `RedisLockAuditRecorder` 实现：每次 `ACQUIRED` / `RELEASED` / `ACQUIRE_FAILED`
追加到 Redis Stream `lock:audit`（字段 `ts/event/lockKey/fenceToken/heldMs/thread`），单次 `RBatch` 管道把
`XADD`（内置 `MAXLEN ~ 1000` 近似裁剪）与 7 天 TTL 合并为 1 次网络往返限制体积，不落库、不参与业务判断；
审计写入异常只记 WARN，不影响临界区与锁释放。
锁不建持久化实例表、不做后台强放锁：锁是瞬态互斥资源，崩溃后由 Redisson 租约到期释放，强制释放会破坏互斥。

以下场景仍保留编程式 `execute`：锁键依赖方法体内解析结果（微信/支付宝异步通知、账单文件解析）、锁只覆盖方法内某个分支
（渠道查单后的状态同步）、锁外必须保留远程渠道调用（退款创建、关单查单）、以及被同类方法内部调用的共享加锁入口
（`OrderRefundStatusService`、`OrderIdempotencyService`、多重重载互调）。这些位置若改为方法级注解会改变锁边界或丢锁。

```mermaid
flowchart TD
    A["业务调用 execute(lockKey, waitTimeMillis, supplier)"] --> B{"lockKey / supplier 非空校验"}
    B -->|"为空"| B1["抛 BizException"]
    B -->|"通过"| C["redissonClient.getLock(lockKey)"]
    C --> D["tryLock(waitTimeMillis, -1, MILLISECONDS)<br/>leaseTime=-1 → 启用 watchdog 自动续期"]
    D --> E{"waitTimeMillis 内是否拿到锁"}
    E -->|"否"| E1["log.warn + 抛 BizException<br/>系统繁忙，请勿重复提交"]
    E -->|"是"| F["Redis Lua 单次 RTT：<br/>SET lock:fence:seq 毫秒初值(NX)<br/>+ EXPIRE 30 天 + INCR<br/>得到单调递增 fenceToken"]
    F --> G["FenceTokenHolder.set(fenceToken)<br/>ThreadLocal 绑定当前线程"]
    G --> H["supplier.get() 执行临界区业务<br/>抢锁 → 业务事务"]
    H --> H1["Mapper 围栏 CAS<br/>SET fence_token = newToken<br/>WHERE ... AND fence_token 小于 newToken"]
    H1 --> I["业务正常返回"]
    H1 -.->|"锁已过期，旧持有者令牌更小"| N1["条件 UPDATE 影响 0 行<br/>旧持有者写入被拒绝"]
    H -->|"业务抛异常"| J["异常向上传播"]
    I --> K["finally 统一清理"]
    J --> K
    K --> K1["FenceTokenHolder.clear()<br/>解除 ThreadLocal 绑定"]
    K1 --> K2{"locked 且 isHeldByThread(threadId)"}
    K2 -->|"是"| K3["lock.unlock()<br/>释放锁，watchdog 停止续期"]
    K2 -->|"否"| K4["不释放<br/>锁已过期或非本线程持有"]
    K3 --> L["返回业务结果 / 抛出原异常"]
    K4 --> L
```

要点：

- `tryLock` 使用 `leaseTime = -1`，持有期间由 Redisson watchdog 自动续期（默认 `lockWatchdogTimeout` 30s，每 1/3 周期续期），调用方不指定过期时间。
- 加锁成功后才用**单条 Lua 脚本**（`SET lock:fence:seq 毫秒初值 NX` + `EXPIRE 30 天` + `INCR`）生成**全局**围栏令牌，一次 RTT 完成初始化、续期与自增；令牌全局单调递增，保证后拿锁者一定拥有更大令牌。同一聚合会被不同业务键的锁先后推进（支付→发货→收货→退款受理），令牌必须跨键可比，否则新锁拿到的令牌可能小于行上已有令牌，合法 CAS 会被静默丢弃。
- 业务事务内的 Repository 从 `FenceTokenHolder.get()` 读取令牌并传给 Mapper，由 Mapper 追加 `SET fence_token = newToken` 与 `WHERE ... AND fence_token <= newToken`。用 `<=` 是因为同一把锁内会连续推进多次状态（如退款单创建后立即定价、受理后立即发起渠道退款），首次 UPDATE 已将行令牌写成当前令牌；陈旧持有者的令牌更小，仍会被拒绝。
- 未持锁时 `FenceTokenHolder.get()` 返回 `null`，围栏条件自动跳过，不影响无锁场景的正常更新。
- 含 `fence_token` 列的核心聚合表：`t_order_info`、`t_payment_order`、`t_refund_order`、`t_refund_info`、`t_bill_import`。
- 拿不到锁是快速失败（抛 `BizException`），不进入自旋重试；重试与结果回放由上层幂等键、状态机负责。
- `InterruptedException` 先 `Thread.currentThread().interrupt()` 再包装抛出，避免中断信号丢失。
- 本项目禁止用 `select ... for update` 作为并发主方案：远程渠道调用期间不得长时间持有数据库行锁。

### 15.8 订单关单

#### 15.8.1 原则

超时消息不能直接把本地订单关掉。必须：

```text
订单超时
→ 查询渠道真实状态
    ├─ 已支付 → 走支付成功统一逻辑
    ├─ 未支付 → 必要时关渠道单
    └─ 渠道无单/已关 → 本地 CAS 关闭
```

这样避免：

```text
本地已经释放库存
但渠道实际上已经收款
```

#### 15.8.2 两条触发路径

```text
RabbitMQ 延迟消息
        +
TimeoutOrderCloseScheduler DB 扫描
```

两者最终调用同一渠道查单/关单逻辑，依赖 CAS 和幂等实现并发安全。

### 15.9 退款模型

退款全流程：

```mermaid
flowchart TD
    A["用户申请 /api/refund-applies"] --> B["RefundPolicy 服务端核算可退额度"]
    B --> C["受理：冻结金额/数量<br/>审批状态 PENDING"]
    C --> D{"管理员审批"}
    D -->|"REJECTED"| D1["拒绝并解冻"]
    D -->|"APPROVED"| E{"货物去向"}
    E -->|"SHIPPED + REFUND_ONLY"| E1["必须指定 goodsDisposition<br/>LOST: locked→lost / RECOVERED: locked→available"]
    E -->|"RETURN_AND_REFUND"| E2["退货签收/质检后 sold→available"]
    E -->|"未发货取消"| E3["locked→available"]
    E -->|"差价 / 重复支付 / 晚到支付"| E4["不动库存"]
    E1 --> F["PaymentChannelRefundApi.executeRefund"]
    E2 --> F
    E3 --> F
    E4 --> F
    F --> G{"渠道结果"}
    G -->|"SUCCESS"| H["applyChannelRefundResult<br/>RefundStatus SUCCESS，冻结转已退"]
    G -->|"PROCESSING"| I["RefundStatus PROCESSING"]
    G -->|"FAILED"| J["RefundStatus FAILED，保留冻结可重试"]
    I --> K["微信退款通知 / 主动查询"]
    K --> H
    I --> L["RefundStatusSyncScheduler<br/>扫描 APPROVED + PROCESSING"]
    L --> K
```

#### 15.9.1 退款类型

业务退款覆盖 6 类语义：

```text
CANCEL_BEFORE_SHIP
RETURN_AND_REFUND
REFUND_ONLY
PRICE_ADJUSTMENT
DUPLICATE_PAYMENT
LATE_PAYMENT
```

其中后两类主要用于系统自动冲正。

#### 15.9.2 防超退

核心策略：

```text
用户申请
→ 服务端 RefundPolicy 计算可退额度
→ 受理时冻结金额/数量
→ 渠道退款/退货流程
→ 成功后冻结转已退
```

前端额度计算仅是 UI 提示，服务端永远是最终权威。

#### 15.9.3 退款与库存

| 场景 | 库存动作 |
|---|---|
| 未发货取消 | `locked → available` |
| 已发货未收货 `REFUND_ONLY`，管理员判定 `LOST` | `locked → lost` |
| 已发货未收货 `REFUND_ONLY`，管理员确认 `RECOVERED` | `locked → available` |
| 已收货 `REFUND_ONLY` | `sold → lost` |
| `RETURN_AND_REFUND` | 退货签收/质检后 `sold → available` |
| 差价退款 | 不动库存 |
| 重复支付冲正 | 不动库存 |
| 晚到支付冲正 | 不动库存 |

原则：**退款成功不等于库存回补。** 是否回补由货物是否实际回仓决定。对于 `SHIPPED + REFUND_ONLY`，管理员受理前必须通过 `goodsDisposition=LOST/RECOVERED` 明确商品去向；后端先完成对应库存结转，再进入渠道退款。`t_refund_order.goods_disposition` 持久化该人工判定，供管理端展示与审计。

#### 15.9.3.1 列表读取批量组装

退款/售后列表按页批量组装，不再按单 N+1：明细用一次 `IN` 查询（`RefundItemRepository.listByRefundNos`），
订单快照用一次 `OrderQueryApi.findByOrderNos`（内部 `/internal/order/refund/batch`），失败原因只对 `FAILED`
单做一次 `IN` 查询（`RefundInfoRepository.listByRefundNos`）。

#### 15.9.4 渠道退款契约（P4a）

退款域不再直接依赖支付域内部的渠道实现，统一经：

```text
cc.ivera.api.payment.PaymentChannelRefundApi
```

| 方法 | 用途 |
|---|---|
| `executeRefund(ChannelRefundCommand)` | 发起渠道退款，返回 `SUCCESS / PROCESSING / FAILED` |
| `queryRefund(ChannelRefundQuery)` | 渠道退款单查询，返回原始报文供排障 |
| `queryRefundStatusForSync(ChannelRefundQuery)` | 单笔退款状态同步 |
| `queryOrderRefundsForSync(orderNo, channel)` | 订单维度渠道退款对账 |
| `processRefundNotify(bodyMap)` | 微信退款通知验签解密，返回解析结果 |

约束：

- 渠道密钥与渠道实现只存在于 payment 上下文；`payment` 包内不引用 `RefundInfoService`、不写 `t_refund_*`。
- 退款成功/处理中/失败的状态回写由退款域 `RefundInfoService.applyChannelRefundResult` 完成。
- P5 物理拆分后退款服务通过 `PaymentChannelRefundRemoteAdapter` 调用同一契约；微信退款通知链路为
  `WxPayRefundNotifyController → PaymentChannelRefundApi.processRefundNotify → RefundApplicationService.applyRefundSync`，
  锁键保持 `refund:order:<refundNo>`。
- 发起渠道退款必须与退款状态推进处于同一把分布式锁内：管理端受理/签收/重试与 V1 兼容受理/查询在 `refund:order:<refundNo>` 锁内执行，
  未发货取消的自动受理与订单维度退款对账在 `refund:create:<orderNo>` 锁内完成事务提交与渠道调用，避免事务提交后锁已释放导致同一退款单被并发重复提交渠道。
- `t_refund_info` 持有 `fence_token`，状态推进 UPDATE 同样带 `fence_token <= newToken` 围栏 CAS。

### 15.10 RabbitMQ 设计

#### 15.10.1 发布可靠性

`RabbitReliabilityConfig` 配合 `application-core.yml`：

```text
publisher-confirm-type = correlated
publisher-returns = true
template.mandatory = true
```

`LocalMessageServiceImpl` 使用 `CorrelationData` 等待 broker confirm；成功后 Outbox 由 `PENDING → SENT`，失败则排期重试。

#### 15.10.2 Transactional Outbox

`t_local_message` 状态：

```text
PENDING → SENT → CONSUMED
   └────────────→ FAILED（发送重试超限）
```

流程：

```mermaid
flowchart TD
    A["业务产生消息"] --> B["插入 t_local_message PENDING"]
    B --> C{"存在业务事务?"}
    C -->|"是"| D["afterCommit 发布"]
    C -->|"否"| E["立即发布"]
    D --> F["等待 broker confirm"]
    E --> F
    F -->|"ACK"| G["CAS 标记 SENT"]
    F -->|"失败/超时"| H["指数退避重新排期"]
    H --> I["LocalMessageSendJob 每30秒扫描"]
    H -->|"超过发送重试上限"| J["FAILED 人工补偿"]
```

消费者业务成功后调用 `markConsumed`。

#### 15.10.3 消费 ACK 策略

当前使用：

```yaml
acknowledge-mode: manual
```

正确语义：

```text
业务处理成功
→ markConsumed
→ Channel.basicAck(deliveryTag, false)
```

异常：

```text
业务方法 / markConsumed / basicAck 抛异常
→ Listener 异常退出
→ Spring Retry
→ 4 次仍失败
→ RejectAndDontRequeue
→ release queue DLX
→ failure queue
```

MANUAL 模式下不在第一次业务异常时手工 `basicNack`，否则会提前结束当前 broker delivery 并破坏既有 Spring Retry；异常必须继续向外抛。对于明确选择忽略的空/无效消息，则显式 `basicAck`，避免长期停留在 unacked。

该链路属于 **at-least-once**：如果业务处理与 `markConsumed` 已成功，但 `basicAck` 因连接异常失败，broker 可能再次投递同一消息；因此消费者侧的分布式锁、状态 CAS、唯一键与 `biz_no` 幂等是 MANUAL ACK 可靠性的必要组成部分。

#### 15.10.4 订单关单 MQ 拓扑

```text
payment.order.close.event.exchange
    ↓ routing: payment.order.close.delay
payment.order.close.delay.queue
    ↓ TTL
payment.order.close.dead-letter.exchange
    ↓ routing: payment.order.close.release
payment.order.close.release.queue
    ↓ OrderCloseConsumer
    └─ retry exhausted / reject
         ↓
payment.order.close.failure.exchange
         ↓ routing: payment.order.close.failure
payment.order.close.failure.queue

人工确认 poison message 后，可按运维流程转入：
payment.order.close.parking-lot.queue
```

#### 15.10.5 支付业务事件拓扑

```text
payment.event.exchange
    ├─ routing: payment.succeeded
    │     → payment.succeeded.order.queue（Order：推进订单支付成功）
    ├─ routing: payment.duplicate
    │     → payment.duplicate.refund.queue（Refund：重复支付冲正，mall-refund-service 消费）
    ├─ routing: payment.late
    │     → payment.late.refund.queue（Refund：晚到支付冲正，mall-refund-service 消费）
    └─ routing: payment.refund.notified
          → payment.refund.notified.refund.queue（Refund：渠道退款结果通知，mall-refund-service 消费）

任意业务队列重试耗尽
    ↓ x-dead-letter-exchange: payment.event.failure.exchange
    ↓ x-dead-letter-routing-key: <原 routingKey>.failure
payment.event.failure.exchange
    ├─ payment.succeeded.failure.queue
    ├─ payment.duplicate.failure.queue
    ├─ payment.late.failure.queue
    ├─ payment.refund.notified.failure.queue
    └─ payment.event.parking.queue
```

事件消息经 `t_local_message` Outbox 在本地事务提交后投递。支付成交事件在 `mall-payment-service` 成交事务内写入；`REFUND_CHANNEL_NOTIFIED` 在支付服务验签解析各渠道退款 Webhook 后写入，由支付服务（`relay-biz-types` 含 `REFUND_CHANNEL_NOTIFIED`）中继投递。跨上下文消费使用 `t_consumer_dedupe(consumer, event_id)` 去重，消费顺序仍为“业务 → 去重回写 → `basicAck`”。

秒杀异步建单使用独立拓扑：

```text
seckill.order.exchange
  └─ seckill.order.create → seckill.order.create.queue（mall-order-service 异步建单）
        ↓ 重试耗尽（x-dead-letter-exchange=seckill.order.failure.exchange）
seckill.order.failure.exchange
        ├─ seckill.order.create.failure.queue
        └─ seckill.order.parking.queue
```

秒杀入口在 Redis Lua 预扣成功后写结果 `QUEUED` 并投递消息；消费者以 `requestId` 去重，成功写 `SUCCESS/orderNo`，业务失败写 `FAILED/reason` 并回补 Redis 预扣。`seckill.async-order.enabled=false` 时回退为同步建单。

网关将 `POST /api/seckill/{id}/order` 与 `POST /api/coupons/{id}/claim` 放在订单通配路由之前，分别执行 IP、userId、activityId 三个独立 `RedisRateLimiter` 令牌桶；每个请求消耗 1 token，任一维度超限返回 429，多实例通过 Redis 共享计数。阈值由各自 Bean 持有，路由只选择 `rate-limiter`，禁止在同一路由堆叠 `redis-rate-limiter.*` 参数（会按 routeId 互相覆盖）。`mall.rate-limit.enabled=false` 时三维均返回 empty key 并跳过 Redis。两条路由还配置 Resilience4j 熔断（20 次窗口、至少 10 次、失败率 50%、5 秒超时、打开 10 秒、半开 3 次），下游异常及 500/502/503/504 触发统一 `forward:/fallback/hot-write`，返回 HTTP 503 与 `{code:503,message:"系统繁忙，请稍后重试",data:null}`。

支付事件拓扑定义在 `mall-infra` 的 `PaymentEventRabbitConfig`，由 `payment.event.topology-enabled=true` 控制，仅在 `mall-payment-service`、`mall-order-service`、`mall-refund-service` 开启；`mall-bill-service` 与两个 BFF 不会因此被动声明队列或连接 RabbitMQ。退款状态同步拓扑（`payment.refund.status-sync.*`）只由 `mall-refund-service` 声明。

#### 15.10.6 退款状态同步 MQ 拓扑

```text
payment.refund.status-sync.event.exchange
    ↓
payment.refund.status-sync.delay.queue
    ↓ TTL
payment.refund.status-sync.dead-letter.exchange
    ↓
payment.refund.status-sync.release.queue
    ↓ RefundStatusSyncConsumer（mall-refund-service）
    └─ retry exhausted
         ↓
payment.refund.status-sync.failure.exchange
         ↓
payment.refund.status-sync.failure.queue

人工长期隔离：
payment.refund.status-sync.parking-lot.queue
```

两个业务失败域完全隔离，不共用 Failure Queue。

#### 15.10.7 Failure Queue 与 Parking Lot

职责区别：

```text
Failure Queue
= 自动进入的最终消费失败队列
= 排障、审计、人工决定是否重放

Parking Lot Queue
= 人工认定暂不应重放的 poison message
= 长期隔离
= 不配置自动回灌
```

DB Scheduler 继续独立保证业务最终一致性，不因为新增 Failure Queue 而删除。

#### 15.10.8 RabbitMQ Queue 参数迁移

`release.queue` 当前已配置：

```text
x-dead-letter-exchange
x-dead-letter-routing-key
```

RabbitMQ 不允许用不同 arguments 重新声明同名已有队列。因此旧环境升级时需要删除旧 Release Queue 后由应用重新声明。具体操作必须遵循 `backend/docs/RABBITMQ_OPERATIONS.md`。

### 15.11 定时任务

| 类 | 所在进程 | 作用 |
|---|---|---|
| `TimeoutOrderCloseScheduler` | `mall-order-service` | DB 最终一致性兜底：按 `payment.order.timeout-scan-ms` 周期扫描超时 `NOTPAY` 订单，重新走渠道反查/必要时关单/CAS 本地状态；单笔失败不阻塞同批其它订单 |
| `RefundStatusSyncScheduler` | `mall-refund-service` | DB 最终一致性兜底：按 `payment.refund.status-sync-scan-ms` 周期扫描 `APPROVED + PROCESSING` 退款，复用 `queryRefundStatus`；单笔失败不阻塞同批其它退款 |
| `LocalMessageSendJob` | `mall-order-service` / `mall-refund-service` / `mall-payment-service` | 每 30 秒只扫描本域 `relay-biz-types` 的 PENDING Outbox 并重投；锁键按应用名隔离 |
| `MockLogisticsSimulationJob` | `mall-order-service` | 模拟物流状态推进 |
| `AutoReceiptScheduler` | `mall-order-service` | 每批最多 200 条扫描送达超时且仍待收货、无退款的运单，复用手动确认收货的锁/CAS/库存结转链路；单笔失败不阻塞同批其它运单 |
| `OrderRequestCleanupScheduler` | `mall-order-service` | 按 `order.request.clean-scan-ms` 周期清理过期 `t_order_request` 幂等记录（每批最多 500 条）；单批失败只记录日志 |
| `CouponExpiryNoticeScheduler` | `mall-order-service` | 按 `coupon.expiry-notice.scan-ms` 在全局锁内扫描提醒窗口内的未使用券，每批最多 200 条；`user_coupon_id` 唯一键与 `MERGE` 保证一券一提醒，单条失败不阻断整批 |
| `LocalMessageCleanupScheduler` | `mall-order-service` / `mall-refund-service` / `mall-payment-service` | 按 `local-message.clean-scan-ms` 周期分批（每批最多 500 条）清理 `CONSUMED` 且超过 7 天的 `t_local_message`、超过 30 天的 `t_consumer_dedupe`；全局锁 `scheduler:local-message-cleanup` 保证每轮只有一个实例执行，单批失败只记录日志 |
| `SagaHistoryCleanupScheduler` | `mall-order-service` | 默认关闭（`order.saga-history.clean-enabled=false`），开启后按 `order.saga-history.clean-scan-ms` 周期分批（每批最多 500 条）清理超过 `order.saga-history.retention-days`（默认 30 天）的成功终态 Saga 根实例（`status=SU`、`compensation_status` 为空、未运行、无子实例）；单批事务内先删 `seata_state_inst` 再条件删 `seata_state_machine_inst`，终态 CAS 校验不一致则回滚；全局锁 `scheduler:saga-history-cleanup` 串行，非成功状态永不自动清理，开启前需先备份 |

注意：

```text
MQ = 快速异步触发
DB Scheduler = 最终一致性兜底
```

两者不是互相替代。

这些后台任务按领域归属启用：`mall-order-service` 带 `@EnableScheduling` / `@EnableRabbit`，执行订单关单消费、支付事件消费、
超时关单扫描、物流模拟、送达超时自动确认收货与下单幂等记录清理，并中继 `ORDER_CLOSE`、`PAYMENT_LATE_ARRIVED`；
`mall-refund-service` 同样开启 Scheduling 与 Rabbit 监听，执行退款冲正消费、退款状态同步消费、渠道退款通知消费（`RefundChannelNotifiedConsumer`）与 `RefundStatusSyncScheduler`，
并中继 `REFUND_SYNC`；`mall-payment-service` 开启 `@EnableScheduling` 但关闭 `spring.rabbitmq.listener.simple.auto-startup`，
只发布支付事件与渠道退款通知事件并中继 `PAYMENT_SUCCEEDED`、`DUPLICATE_PAYMENT_DETECTED`、`REFUND_CHANNEL_NOTIFIED`，不消费队列。
Outbox 中继按领域拆分后，`LocalMessageSendJob` 在各域服务内只扫描 `local-message.relay-biz-types` 指定的 biz_type，
锁键按应用名隔离（`scheduler:local-message-send:{spring.application.name}`），避免多进程共用单键导致其它域消息长期得不到投递；
`mall-user-bff`、`mall-admin-bff` 与 `mall-bill-service` 配置 `local-message.relay-enabled=false`，不再扫描 `t_local_message`。
`LocalMessageCleanupScheduler` 复用同一开关，仅在开启 Outbox 中继的域服务内生效，以全局锁串行执行，避免多进程重复清理。
Seata 状态机存储（`seata_state_machine_inst` / `seata_state_inst`）由 Seata 引擎持有时序；`SagaHistoryCleanupScheduler`（默认关闭）按官方机制评估后只清理超过保留期的成功终态根实例，非成功状态（`RU/UN/FA/SK`、补偿中、已补偿、仍运行）永不自动清理，开启前需先备份。
`mall-admin-bff` 刻意不开启 `@EnableScheduling` / `@EnableRabbit`，并通过 `spring.rabbitmq.listener.simple.auto-startup=false`
关闭 MQ 监听，避免重复消费或重复执行定时扫描。

### 15.12 支付渠道配置

主要表：

```text
t_payment_channel
t_payment_app
```

`PaymentConfigLoader` 负责加载/缓存支付配置；管理后台可以维护渠道与应用，`/api/payment-config/reload` 用于刷新缓存。
应用配置直接复用已加载的启用渠道缓存，`sortOrder` 随应用配置一起缓存，默认应用选择不再逐次查库。
支付配置的持久化、缓存与渠道密钥只归属 `mall-payment-service`；BFF 通过 `PaymentConfigGateway` 远程契约读取。

支付商户参数不应再散落成新的本地 properties 文件。敏感配置不得在新增代码或文档中硬编码真实生产值。

支付渠道实现与渠道密钥只归属 payment 上下文；订单域与退款域只能经 `api.payment` 契约（如 `PaymentChannelRefundApi`）触达渠道。`/api/wx-pay/**`、`/api/ali-pay/**`、`/api/payment-*/**` 属于支付应用接口，由网关直连 `mall-payment-service`；全部渠道支付与退款 Webhook（`/api/stripe-pay/**`、`/api/paypal-pay/**`、`/api/yungouos-pay/**`、`/api/wx-pay/**`）同样由 `mall-payment-service` 统一收口验签，解析后写 Outbox 发布 `REFUND_CHANNEL_NOTIFIED`，退款服务消费后回写 `t_refund_*`。退款申请、退款查询与订单取消前缀由网关直连 `mall-refund-service`；`PaymentChannelRefundApi` 只保留退款发起与查询，不再承载 Webhook 验签。

### 15.13 Excel 库存导入

流程：

```text
上传 xlsx
→ 创建 t_stock_import
→ 存储文件（local / minio）
→ 管理端 Luckysheet 编辑/核对
→ 确认入库
→ 每行库存调整
→ 写 MANUAL_ADJUST 库存流水
```

存储抽象支持：

```text
LocalStockImportFileStore
MinioStockImportFileStore
StockImportFileStorage
```

`t_stock_import.storage_type` 记录每个历史文件实际使用的存储后端，切换全局配置后仍可按记录读取旧文件。

导入记录查询：`GET /api/admin/stock/imports` 服务端分页（`page`/`size`，默认 1/10，上限 200，创建时间倒序）；`GET /api/admin/stock/imports/{id}` 按 id 读取单条记录（含明细），供 Excel 编辑器直接定位，不再依赖列表全量返回。

库存维护页与 Excel 编辑器不再在页面加载时拉取全量商品目录：批量结果的商品名称通过 `POST /api/admin/products/batch`（按 id 批量查询）补全；下载模板时按 `GET /api/admin/products/page`（`size=200`）逐页聚合商品 id/标题生成；商品存在性校验由服务端 `StockImportServiceImpl.validateItems` 在保存/确认入库时按商品 ID 批量查询（单次 `IN` 查询）完成。用户端与管理端的全量商品列表接口（`GET /api/product/list`、`GET /api/admin/products`）已移除，页面统一使用 `/page` 分页与 `/batch` 批量查询。

### 15.14 账账核对

对账全流程：

```mermaid
flowchart TD
    A["上传渠道账单 XLSX<br/>/api/reconciliation/imports"] --> B["WxTradeBillParser<br/>固定 Asia/Shanghai 解析"]
    B --> C["幂等：文件 SHA-256 + 账单日期/种类互斥"]
    C --> D["Redisson 分布式锁"]
    D --> E["t_bill_import / t_bill_record<br/>渠道交易账"]
    E --> F["BillReconcileServiceImpl 双向扫描"]
    F --> G["正向：渠道 → 平台<br/>channel_order_no ↔ PaymentOrder.channel_order_no"]
    F --> H["反向：平台 → 渠道<br/>按 PaymentOrder.paid_time 日切"]
    F --> I["退款：refund_no ↔ RefundOrder.refund_no<br/>按 success_time 日切"]
    G --> J{"逐笔匹配一致？"}
    H --> J
    I --> J
    J -->|"不一致"| K["t_bill_reconcile_discrepancy<br/>PAY_* / REFUND_* 差异"]
    J -->|"一致"| L["无差异"]
    K --> M["汇总：支付/退款笔数+金额+净额一致<br/>且不存在 OPEN 差异"]
    L --> M
    M --> N{"balanced"}
    N -->|"true"| O["平账"]
    N -->|"false"| P["drilldown 下钻人工核验"]
```

#### 15.14.1 双账本模型

```text
渠道交易账
  t_bill_import
      └── t_bill_record
              ↕
        BillReconcileServiceImpl
        正向渠道→平台 + 反向平台→渠道
              ↕
平台交易账
  ├── t_payment_order
  └── t_refund_order

差异审计
  └── t_bill_reconcile_discrepancy
```

`t_payment_info` / `t_refund_info` 仍承担渠道通知与渠道退款同步记录职责，但账账核对的平台权威账本分别是 `PaymentOrder` 与 `RefundOrder`。这样可以完整保留“一个订单 1:N 支付尝试”的逐笔语义，避免按 `order_no` 聚合后掩盖重复支付。

#### 15.14.2 匹配键与日切口径

支付逐笔匹配优先级：

```text
channel Bill 微信订单号
    ↕
PaymentOrder.channel_order_no

order_no 仅用于精确流水缺失时辅助定位，不作为聚合键
```

退款使用：

```text
渠道商户退款单号 ↔ RefundOrder.refund_no
```

统一以 `Asia/Shanghai` 切账：支付按 `paid_time`，退款按 `success_time`，时间范围为 `[当天00:00, 次日00:00)`。`WxTradeBillParser` 同样固定使用该时区解析渠道账单时间。

Stripe 家族（`STRIPE` / `APPLE_PAY` / `GOOGLE_PAY`）的渠道账单通过 `ChannelBillPullService` 实时查询 Stripe API 获取。钱包渠道按实际使用的钱包类型严格过滤：支付从 `PaymentIntent.payment_method_details.card.wallet.type` 取值，退款从其 expand 后的 `payment_intent.payment_method_details.card.wallet.type` 取值。`APPLE_PAY` 只收 `apple_pay`、`GOOGLE_PAY` 只收 `google_pay`，普通卡（钱包类型为空）不会混入钱包渠道账单；`STRIPE` 收取全部。禁止使用 `payment_method_options.card.wallet`（该字段是请求选项 `auto`/`never`，不是实际钱包类型）。

#### 15.14.3 账单类型与差异

支持 `ALL / SUCCESS / REFUND`。`ALL` 中 `REFUND/REVOKED` 行属于已发生的渠道退款/冲减流水，不要求状态字段一定为 `SUCCESS`。

支付差异：

```text
PAY_CHANNEL_ONLY
PAY_LOCAL_ONLY
PAY_AMOUNT_MISMATCH
PAY_STATUS_MISMATCH
PAY_SERIAL_MISMATCH
PAY_BIZ_NO_MISMATCH
PAY_CHANNEL_DUPLICATE
PAY_LOCAL_DUPLICATE
```

退款差异：

```text
REFUND_CHANNEL_ONLY
REFUND_LOCAL_ONLY
REFUND_AMOUNT_MISMATCH
REFUND_STATUS_MISMATCH
REFUND_CHANNEL_DUPLICATE
```

差异单同时记录渠道侧 `biz_no/channel_serial_no` 与平台侧 `local_biz_no/local_ledger_no/local_serial_no`，使人工核账能直接定位平台支付单/退款单和渠道流水。

#### 15.14.4 汇总平衡

除逐笔核对外，`GET /api/reconciliation/imports/{importNo}/summary` 计算：

```text
渠道净交易额 = 渠道支付金额 - 渠道退款/冲减金额
平台净交易额 = PaymentOrder.SUCCESS.paidAmount - RefundOrder.SUCCESS.refundAmount
净差额       = 渠道净交易额 - 平台净交易额
```

只有支付笔数/金额、退款笔数/金额、净额全部一致且不存在 `OPEN` 差异时才 `balanced=true`，防止差错金额互相抵消形成伪平账。当前口径为交易账，不包含渠道手续费；手续费应进入资金/结算账核对。

#### 15.14.5 幂等与性能

```text
文件 SHA-256
→ 账单日期/种类互斥
→ Redisson 分布式锁
→ 差异落库前去重
→ DB 唯一约束
→ 批次状态
```

平台日切查询使用组合索引：

```text
idx_payment_order_channel_status_paid_time(channel, status, paid_time)
idx_refund_order_status_success_time(status, success_time)
```

退款来源支付渠道通过 `payment_no` 集合批量查询，避免逐退款 N+1。对账在上传后同步执行，不经过 RabbitMQ。

账单解析不构建整本工作簿 DOM；批次流水与差异单按每批 500 条多值插入；跨服务渠道账/平台账集合查询按 500 个单号分片后合并。批次汇总由 `t_bill_record` 按 `record_type` 聚合 SQL 完成（退款只统计已结算状态），差异总数与 `OPEN` 数走 `COUNT(*)`；对账比对查询不读取 `raw_line` CLOB，只有核验下钻按需读取原始行。

#### 15.14.6 核验下钻

差异列表支持单条数据下钻：

```text
差异单 t_bill_reconcile_discrepancy
        ↓
GET /api/reconciliation/discrepancies/{id}/drilldown
        ↓
渠道账原始行 t_bill_record.raw_line
        +
平台账本候选记录 PaymentOrder / RefundOrder
        +
业务单号 / 渠道流水号 / 金额 / 状态逐字段核验
```

下钻按差异单已有 `biz_no/channel_serial_no/local_biz_no/local_ledger_no/local_serial_no` 定位双方记录。支付侧保留同订单多个 PaymentOrder 候选，不能为了展示方便按 `order_no` 折叠；退款侧通过 `refund_no` 定位，并补充来源 `payment_no` 与支付渠道。普通账单流水 VO 不返回 `raw_line`，避免批量列表携带大文本；只有下钻专用 VO 返回 XLSX 原始行快照用于审计。

#### 15.14.7 资金/结算账核对

资金/结算账与交易账严格分离，避免把渠道手续费、结算净额混入交易净额：

```text
交易账（只读汇总）
  t_bill_record
      ├── 支付总额 sum(PAY.total_amount)
      ├── 退款总额 sum(REFUND.refund_amount)
      └── 手续费   sum(fee_amount)
              ↓
预期净额 = 支付总额 - 退款总额 - 手续费
              ↕
实际结算净额
  t_payout（status=SUCCESS 的 net_amount 之和）
              ↓
差异 = 实际结算净额 - 预期净额
  ├── 0：平衡；若存在 OPEN 差异单则仍判不平衡
  └── ≠0：写入 t_payout_reconcile_discrepancy（biz_key 幂等）
```

- `t_payout`：`payout_no` 平台结算单号、`channel_payout_no` 渠道结算单号（`(channel_code, channel_payout_no)` 幂等）、`gross_amount/fee_amount/net_amount` 均为分，`status` 为 `PENDING/SUCCESS/FAILED`。
- `t_payout_reconcile_discrepancy`：幂等键 `biz_key = channelCode:billDate:AMOUNT_MISMATCH`，记录预期净额、实际净额与差额；差额消除后自动核销为 `RESOLVED`，也支持管理员人工标记处理。
- 汇总接口 `GET /api/reconciliation/payouts/summary?channelCode=&billDate=`；登记 `POST /api/reconciliation/payouts`；差异分页 `GET /api/reconciliation/payouts/discrepancies`；人工处理 `POST /api/reconciliation/payouts/discrepancies/{id}/resolve`。以上均要求管理员登录。
- 交易账汇总只统计已结算退款状态（`SUCCESS/REFUND/REVOKED`），手续费只在本口径核对，不回流交易账净额。
- 当前 Payout 由管理端人工登记（或按渠道结算单号幂等补录），尚未接入渠道 Payout API 自动拉取。

### 15.15 用户与认证

主要组件位于 `user`（认证编排在 `user.application`，Token/密码/登录守卫在 `user.infrastructure.security`）与 `shared.security`（跨服务共享的 `AuthPrincipal` / `AccessTokenVerifier` 契约）。

能力：

- 注册/登录。
- Access Token + Refresh Token；Access Token 携带会话 `sid`。
- Redis 会话注册表：一次登录一个 `sid`，记录设备 IP / UA / 最近活跃时间；Refresh Token 只存 SHA-256 并一次性轮换。
- Refresh Token 重放检测：已使用的 Refresh Token 再次出现时吊销整个会话。
- 401 single-flight Refresh。
- 退出登录只下线当前设备；修改密码 / 管理员重置密码会清空该用户全部会话。
- 管理员会话治理：查询某用户在线设备、踢单设备、踢全部。
- 登录失败按用户名计数。
- 密码重置申请。
- 管理员处理重置申请。
- 收货地址管理。
- 三级行政区划。

登录与会话流程：

```mermaid
flowchart TD
    A["POST /api/auth/login"] --> B["网关 /api/** → mall-user-bff AuthController"]
    B --> C["mall-user-service 校验账号密码"]
    C --> D{"校验结果"}
    D -->|"失败"| E["按用户名累计失败次数并返回错误"]
    D -->|"成功"| F["创建会话 sid<br/>签发 Access Token + Refresh Token"]
    F --> G["Redis 会话注册表<br/>sid / IP / UA / 最近活跃<br/>Refresh 仅存 SHA-256"]
    G --> H["返回 Token"]
    H --> I["后续请求携带 Access Token"]
    I --> J{"Token 与 sid 会话校验"}
    J -->|"有效"| K["放行"]
    J -->|"401"| L["single-flight Refresh"]
    L --> M{"Refresh Token 是否已被使用"}
    M -->|"未使用"| N["一次性轮换，刷新会话"]
    N --> I
    M -->|"重放"| O["吊销整个会话"]
    O --> P["强制重新登录"]
    K --> Q["退出登录：仅下线当前设备"]
    F --> R["改密 / 管理员重置：清空该用户全部会话"]
```

管理员角色禁止进入购物车和用户结算下单链路。

### 15.16 Controller 导览

当前对外共 24 个 Controller，按归属进程拆分：admin-bff 5 个（`/api/admin/**`），
user-bff 5 个（用户与购物车路由），payment-service 6 个（`/api/wx-pay*`、`/api/ali-pay`、`/api/payment-*`），
refund-service 6 个（退款申请、退款查询、管理端退款与订单取消），bill-service 2 个（`/api/reconciliation/**` 交易账与 `/api/reconciliation/payouts/**` 资金/结算账）。
Controller 保留原包名 `cc.ivera.<context>.interfaces`，仅物理位置在所属 BFF 或领域服务模块中；
用户领域实现位于 `mall-user-service`，商品与库存领域实现位于
`mall-product-service`，订单与物流实现位于 `mall-order-service`，支付领域实现位于 `mall-payment-service`，
退款领域实现位于 `mall-refund-service`，账单核对实现位于 `mall-bill-service`。领域服务分别以
`UserInternalController`（`/internal/user/**`）、`CartInternalController`（`/internal/cart/**`）、`ProductInternalController`
（`/internal/product/**`）、`OrderInternalController`（`/internal/order/**`）、`PaymentInternalController`
（`/internal/payment/**`）、`RefundInternalController`（`/internal/refund/**`）提供服务间契约，不经过网关；
账单服务只作为内部契约调用方，不暴露 `/internal/**`。BFF 不持有独立写逻辑，`mall-core` 只保留两个 BFF 使用的远程适配器与共享配置。

#### 15.16.1 用户与公共能力（user-bff）

| Controller | 前缀 | 主要职责 |
|---|---|---|
| `AuthController` | `/api/auth` | 注册、登录、刷新、退出、密码 |
| `RegionController` | `/api/regions` | 行政区划 |
| `UserAddressController` | `/api/user/address` | 地址 CRUD |
| `ProductController` | `/api/product` | 商城商品；`/page` 提供 `page`/`size` 服务端分页 |
| `CartController` | `/api/cart` | 购物车 |

#### 15.16.2 订单（order-service）

| Controller | 前缀 | 主要职责 |
|---|---|---|
| `CheckoutController` | `/api/checkout` | 下单（必填 `Idempotency-Key`）、订单详情/列表（`page`/`size` 服务端分页）、支付入口、用户查单 |
| `OrderInfoController` | `/api/order-info` | 订单列表/渠道状态查询 |
| `OrderShipmentController` | `/api/order` | 物流、确认收货 |
| `AdminOrderShipmentController` | `/api/admin/order` | 管理端全部订单（`page`/`size` 服务端分页，返回 `total`）、待发货（`page`/`size` 服务端分页，按支付时间升序）、发货、线下收款、强制关单、渠道查单、订单物流信息（`/{orderNo}/shipment`）、支付尝试（`/{orderNo}/payment-orders`）；支付尝试、物流、退款单（`/api/admin/refund/order/{orderNo}`）均在详情内按需加载 |
| `AdminSalesStatsController` | `/api/admin/order/stats` | 管理端销售统计：收入总览与月销售额/渠道构成（`/overview`）、商品维度成交率/退单率/坏单率/销售额排行（`/products`，服务端分页） |
| `CouponController` / `AdminCouponController` | `/api/coupons`、`/api/admin/coupons` | 优惠券模板管理、领券中心、CAS 扣配额领券、结算核销与未支付关单自动退回 |
| `CouponNotificationController` | `/api/coupons/notifications` | 当前用户优惠券消息分页、未读数与按用户归属标记已读 |
| `SeckillController` / `AdminSeckillController` | `/api/seckill`、`/api/admin/seckill` | 秒杀活动管理；抢购由 Redis Lua 预扣后 MQ 异步建单（`seckill.order.create.queue`），`GET /api/seckill/order-result/{requestId}` 轮询结果；超时关单配额补偿 |

`OrderInternalController` 暴露 `/internal/order/**`，供支付/退款服务读取订单、冻结/释放退款额度、补库存守卫与关单。

#### 15.16.3 退款（refund-service）

| Controller | 前缀 | 主要职责 |
|---|---|---|
| `RefundApplyController` | `/api/refund-applies` | 用户退款申请（`page`/`size` 服务端分页）/ 管理端退款列表（分页） |
| `RefundApplicationController` | 方法级兼容路由 | 兼容退款入口、`/api/wx-pay/refunds`、`/api/ali-pay/trade/refund` |
| `RefundInfoController` | `/api/refund-info` | 退款查询（仅管理员可访问，列表最多返回 200 条） |
| `PaymentRefundQueryController` | `/api/wx-pay/query-refund/**`、`/api/ali-pay/trade/fastpay/refund/**` | 退款查询 |
| `AdminRefundOrderController` | `/api/admin/refund` | 管理端退款 |
| `RefundOrderCancelController` | `/api/order/{orderNo}/cancel` | 已支付订单取消/退款编排 |

`RefundInternalController` 暴露 `/internal/refund/ledger`、`/internal/refund/ledger/success`，供 `mall-bill-service` 账单对账远程读取退款账。
渠道退款 Webhook（微信 `/api/wx-pay/refunds/notify`、YunGouOS `/api/yungouos-pay/refund/notify`、Stripe `/api/stripe-pay/refund/webhook`、PayPal `/api/paypal-pay/refund/webhook`）不再由退款服务接收，统一由支付服务收口验签并通过 `REFUND_CHANNEL_NOTIFIED` 事件通知退款域回写；退款服务侧由 `RefundChannelNotifiedConsumer` 消费该事件。

#### 15.16.4 支付（payment-service）

| Controller | 前缀 |
|---|---|
| `WxPayController` | `/api/wx-pay` |
| `WxPayV2Controller` | `/api/wx-pay-v2` |
| `AliPayController` | `/api/ali-pay` |
| `PaymentAppController` | `/api/payment-app` | 支付应用配置；`/list-all` 服务端分页（`page`/`size`，默认 1/10，上限 200） |
| `PaymentChannelController` | `/api/payment-channel` |
| `PaymentConfigController` | `/api/payment-config` |

支付服务同时承载全部渠道的支付与退款 Webhook：`StripePayController`（`/api/stripe-pay/webhook` 支付、`/api/stripe-pay/refund/webhook` 退款）、`PayPalPayController`（`/api/paypal-pay/webhook` 支付、`/api/paypal-pay/refund/webhook` 退款）、`YunGouOsPayController`（`/api/yungouos-pay/refund/notify` 退款）与 `WxPayRefundNotifyController`（`/api/wx-pay/refunds/notify` 退款）。退款回调验签解析后写 Outbox 发布 `REFUND_CHANNEL_NOTIFIED`，由退款服务消费回写 `t_refund_*`，支付服务自身不写退款表。退款查询 `/api/wx-pay/query-refund/**`、`/api/ali-pay/trade/fastpay/refund/**` 仍由 refund-service 的 `PaymentRefundQueryController` 承载，再经 `PaymentChannelRefundApi` 远程触达支付服务。

#### 15.16.5 管理能力（admin-bff）

| Controller | 前缀 |
|---|---|
| `AdminProductController` | `/api/admin/products` | 商品管理；`/page` 提供 `page`/`size` 服务端分页，`/batch` 按 id 批量查询（供库存导入补全商品名称） |
| `StockAdminController` | `/api/admin/stock` |
| `AdminUserController` | `/api/admin/users` |
| `AdminUserSessionController` | `/api/admin/users/{userId}/sessions` |
| `AdminPasswordResetRequestController` | `/api/admin/password-reset-requests` | 密码重置申请（分页，待处理优先） |

#### 15.16.6 账单能力（bill-service）

| Controller | 前缀 |
|---|---|
| `ReconciliationController` | `/api/reconciliation` | 上传/重新对账、批次分页、流水分页、差异分页、核验下钻 |
| `PayoutLedgerController` | `/api/reconciliation/payouts` | Payout 登记/分页、结算账汇总、资金/结算账差异分页与人工处理 |

### 15.17 前端导览

#### 15.17.1 user-ui

开发端口：`3000`。界面仅面向手机端适配：应用画布最大宽度 480px，手机维持双列商品卡片、单列地址/支付/个人中心与底部导航；宽屏浏览器中仅居中展示手机界面，不扩展桌面/平板布局。Header、搜索、商品卡、列表卡、表单、登录页和底部导航共享统一设计 token。UI 重构只调整展示层，不改变 API、路由、支付、订单、退款或购物车业务逻辑。

| 路由 | 页面 |
|---|---|
| `/` | 商品首页（服务端分页，支持 `?q=` 标题搜索） |
| `/login` | 登录/注册/找回密码 |
| `/cart` | 购物车与结算 |
| `/orders` | 订单、支付、查单、物流、退款入口；列表与详情弹窗展示券名和抵扣金额 |
| `/marketing` | 秒杀、领券中心与我的优惠券；站内消息已读后跳转至此 |
| `/refund-applications` | 退款申请 |
| `/account` | 用户中心 |
| `/addresses` | 地址管理 |
| `/success` | 支付成功 |

`/orders-v2` 当前只是重定向到 `/orders` 的兼容路由。

订单页的微信扫码弹窗按单号轮询 `/api/checkout/orders/{orderNo}/pay-query` 自动感知支付结果，物流轮询仅在页面可见时执行；支付宝支付在用户点击手势内同步开窗以避免浏览器拦截；退款申请编辑按单号按需加载订单明细；购物车新建收货地址会同时提交省市区名称与行政区划编码。顶部搜索框将关键字以 `?q=` 传给首页并按商品标题过滤；登录后全站 Header 每 60 秒刷新优惠券未读数，消息弹层展示最近 10 条并在点击未读消息时标记已读；省市区树在模块级缓存 Promise；演示商品图使用本地内联 SVG，不依赖外部生图服务。

#### 15.17.2 admin-ui

开发端口：`3002`。顶部“前台首页”在新页签打开用户商城（`VITE_USER_UI_URL`，默认 `http://localhost:3000`）；非管理员 Token 会被清除并回到登录页；各列表页统一绑定加载态，接口错误仅由 `request.js` 拦截器提示一次。对账页的汇总/流水/差异/下钻抽屉与差异处理弹窗拆分为 `src/components/reconciliation/` 下的独立组件；支付配置中的密钥字段使用密码输入框。Luckysheet 编辑器与 SheetJS（`xlsx`）均为按需动态加载：Luckysheet 的脚本与样式仅在进入 `/admin/stock-edit/:id` 时注入并在退出时 `destroy`，`xlsx` 仅在库存导入/模板下载/账单转换动作触发时加载，不再作为首屏同步阻塞资源。

| 路由 | 功能 |
|---|---|
| `/admin/orders` | 订单管理 |
| `/admin/sales-stats` | 销售统计（收入统计、月销售额、商品成交率/退单率/坏单率） |
| `/admin/marketing` | 秒杀与优惠券管理 |
| `/admin/shipping` | 发货管理 |
| `/admin/products` | 商品/库存（服务端分页） |
| `/admin/refunds` | 退款管理 |
| `/admin/users` | 用户管理 |
| `/admin/reset-requests` | 密码重置申请 |
| `/admin/reset-password` | 直接重置密码 |
| `/admin/stock-maintenance` | Excel 库存维护 |
| `/admin/stock-edit/:id` | Luckysheet 全屏编辑 |
| `/admin/download` | 账单下载 |
| `/admin/payment-config` | 支付配置 |
| `/admin/reconciliation` | 对账 |

### 15.18 application.yml 关键配置

共享配置位于 `mall-core/src/main/resources/application-core.yml`，两个 BFF 通过 `spring.config.import: classpath:application-core.yml`
引入；各自的 `server.port`、`spring.application.name` 与进程级开关留在 BFF 自己的 `application.yml`。
`mall-user-service` 使用独立的 `application.yml` 配置 DM8、Redis、Jackson、MyBatis、JWT 与商品服务远程地址；
`mall-product-service` 使用独立的 `application.yml` 配置 DM8、Jackson、MyBatis 与库存导入存储；
`mall-payment-service` 使用独立的 `application.yml` 配置 DM8、Redis、RabbitMQ、支付渠道/认证与订单服务远程地址；
`mall-refund-service` 使用独立的 `application.yml` 配置 DM8、Redis、RabbitMQ、退款 MQ/扫描周期与订单/支付/商品服务远程地址。
这些领域服务都不导入 `application-core.yml`。

| 配置 | 作用 |
|---|---|
| `server.port` | `mall-user-service` 默认 8083、`mall-cart-service` 默认 8089、`mall-product-service` 默认 8084、`mall-order-service` 默认 8085、`mall-payment-service` 默认 8086、`mall-refund-service` 默认 8087、`mall-bill-service` 默认 8088、`mall-user-bff` 默认 8081、`mall-admin-bff` 默认 8082、`mall-gateway` 默认 8080（均可用 `SERVER_PORT` 覆盖） |
| `spring.cloud.nacos.discovery.*` / `spring.cloud.nacos.config.*` | 服务注册与配置中心连接（默认 `127.0.0.1:8848`）；`NACOS_ENABLED=false` 时同时关闭注册与配置导入 |
| Nacos 配置存储 | DB 模式落在 DM8（`SPRING_DATASOURCE_PLATFORM=dm`）：官方镜像只内置 MySQL 方言，达梦方言由 `backend/nacos/dm-plugin` 编译出的 Mapper 插件提供（挂载到 `/home/nacos/plugins`），表由 `env/nacos/schema/nacos-schema.sql` 创建；Nacos 3.x 会把 `tenant_id=''` 与 `'public'` 各写一份做兼容，属预期 |
| `spring.config.import` | `optional:nacos:<应用名>.yaml`；`optional:` 保证 Nacos 不可达时回落到本地同值配置 |
| `spring.cloud.openfeign.client.config.default.*` | 内部 Feign 调用默认连接/读取超时 3000/10000ms |
| `user.service.base-url` / `product.service.base-url` / `payment.service.base-url` / `order.service.base-url` / `refund.service.base-url` | Feign 直连地址覆盖项（`USER_SERVICE_BASE_URL` 等）；默认留空，走 Nacos 服务发现 + LoadBalancer |
| `spring.cloud.openfeign.client.config.mall-product-service.*` | 商品服务按服务名覆盖超时：连接 3000ms、读取 30000ms（库存导入请求体较大） |
| `spring.application.name` | 决定 Nacos 注册服务名（`mall-user-service`、`mall-order-service` 等）与配置 Data ID 前缀 |
| `spring.cloud.nacos.discovery.namespace` / `group` | 注册与配置使用的 namespace / group，默认空 / `DEFAULT_GROUP` |
| `spring.rabbitmq.listener.simple.auto-startup` | `mall-admin-bff`、`mall-payment-service` 与 `mall-bill-service` 设为 `false`，关闭该进程的 MQ 监听；退款服务保持开启以消费退款队列；用户服务、商品服务与账单服务不消费 MQ |
| `local-message.relay-enabled` | 按领域开启：`mall-order-service`、`mall-refund-service`、`mall-payment-service` 为 `true`，`mall-user-bff`、`mall-admin-bff`、`mall-bill-service` 为 `false`；配合 `local-message.relay-biz-types` 只中继本域 biz_type |
| `spring.datasource.*` | DM8；连接串固定追加 `connectTimeout=30000&socketTimeout=60000`，避免网络中断后查询线程长期挂起 |
| `spring.datasource.hikari.*` | 连接池上限：常规服务 `minimum-idle=2` / `maximum-pool-size=10`，低频 `mall-bill-service` 为 `1` / `5`；两个 BFF 的池参数由 `application-core.yml` 统一提供 |
| `spring.cloud.gateway.server.webflux.httpclient.*` | 网关下游连接超时 3000ms、响应超时 15s；超时与 404/503 统一由 `GatewayErrorWebExceptionHandler` 返回 `{code:500,message,data:null}` 结构 |
| `spring.data.redis.*` | Redis |
| `spring.rabbitmq.*` | RabbitMQ 连接、confirm、returns、MANUAL ACK、Retry |
| `payment.auth.access-ttl-seconds` | Access Token TTL |
| `payment.auth.refresh-ttl-seconds` | Refresh Token TTL |
| `payment.auth.jwt-secret` | JWT 签名密钥 |
| `payment.order.expire-minutes` | 订单业务超时 / Order Close delay TTL |
| `payment.order.timeout-scan-ms` | TimeoutOrderCloseScheduler DB 兜底扫描周期，默认 60000ms |
| `payment.order.timeout-close-enabled` | 超时关单扫描开关，默认 `true`，由 `@ConditionalOnProperty` 控制 |
| `coupon.expiry-notice.enabled` | 优惠券到期站内提醒开关，默认 `true`（`COUPON_EXPIRY_NOTICE_ENABLED`） |
| `coupon.expiry-notice.ahead-hours` | 到期前提醒窗口，默认 `24` 小时（`COUPON_EXPIRY_NOTICE_AHEAD_HOURS`） |
| `coupon.expiry-notice.scan-ms` | 到期提醒扫描周期，默认 `300000ms`（`COUPON_EXPIRY_NOTICE_SCAN_MS`） |
| `logistics.mock.enabled` | 模拟物流推进开关，默认 `true`，由 `@ConditionalOnProperty` 控制 |
| `order.auto-receipt.enabled` | 送达超时自动确认收货开关，默认 `true`，由 `@ConditionalOnProperty` 控制 |
| `order.auto-receipt.timeout-ms` | 送达后自动确认收货等待时限，默认 `604800000`（7 天） |
| `order.auto-receipt.scan-ms` | AutoReceiptScheduler DB 扫描周期，默认 `60000ms` |
| `order.saga-history.clean-enabled` | Saga 成功终态实例历史清理开关，默认 `false`，由 `@ConditionalOnProperty` 控制 |
| `order.saga-history.retention-days` | Saga 成功终态实例保留天数，默认 `30` |
| `order.saga-history.clean-scan-ms` | SagaHistoryCleanupScheduler 扫描周期，默认 `600000ms` |
| `payment.refund.status-sync-delay-ms` | Refund Sync MQ 延迟时间，默认 60000ms |
| `payment.refund.status-sync-scan-ms` | RefundStatusSyncScheduler DB 兜底扫描周期，默认 60000ms |
| `refund.status-sync-enabled` | 退款状态同步兜底扫描开关，默认 `true`，由 `@ConditionalOnProperty` 控制 |
| `mall.rate-limit.enabled` | 网关热点营销写接口限流开关，默认 `true`；设为 `false` 时 IP/用户/活动三维均返回 empty key，配合 `deny-empty-key=false` 跳过 Redis |
| `mall.rate-limit.max-requests-per-second` | 网关 IP 维度 Redis 令牌桶 replenish/burst，默认均为 `10`（`RATE_LIMIT_IP_RPS`） |
| `mall.rate-limit.max-requests-per-user-per-second` | 网关登录用户维度 Redis 令牌桶 replenish/burst，默认均为 `5`（`RATE_LIMIT_USER_RPS`）；用户 ID 由网关用 `payment.auth.jwt-secret` 本地校验 Access Token 后解析，非法/过期/缺失时只跳过用户维度 |
| `mall.rate-limit.max-requests-per-activity-per-second` | 网关活动/资源维度 Redis 令牌桶 replenish/burst，默认均为 `500`（`RATE_LIMIT_ACTIVITY_RPS`），键为 `seckill:{id}` 或 `coupons:{id}` |
| `server.forward-headers-strategy` | 网关固定为 `none`，保留 `X-Forwarded-For` 供 IP KeyResolver 解析；生产应只在可信代理后开放网关，避免客户端伪造该头绕过 IP 限流 |
| `CORS_ALLOWED_ORIGINS` | 网关 CORS 允许来源，默认 `http://localhost:3000,http://localhost:3002`（`"*"` 不再作为默认值） |
| `X-Forwarded-For` | 网关 `TrustedForwardedHeaderFilter` 会用直连来源地址覆盖客户端传入值，下游 BFF 取首个元素作为客户端 IP；直接访问 BFF 时回落到 `RemoteAddr` |
| `prod` profile | 激活后 `ProductionSecretGuard` 校验 DM / RabbitMQ / Redis 口令、JWT 密钥、MinIO 凭据与 Nacos 密码，命中仓库默认值或为空即启动失败 |
| `INTERNAL_AUTH_TOKEN` | 内部契约 `/internal/**` 令牌（`internal.auth.token`）。配置后服务端校验 `X-Internal-Token`，Feign 自动附加；未配置时保持本地直连可用，生产必须注入 |
| 支付渠道凭据 | `/api/payment-channel/**`、`/api/payment-app/channels` 返回的 `privateKey/apiV3Key/partnerKey/merchantPrivateKey` 统一掩码为 `******`；编辑回传掩码值时保留数据库原值 |
| `stock.import.storage` | 商品服务 Excel 导入存储：默认 `local`，可切 `minio` |
| `stock.import.dir` | 商品服务本地文件目录 |
| `stock.import.minio.*` | 商品服务 MinIO 配置 |
| `management.zipkin.tracing.endpoint` | Zipkin 上报地址，默认 `http://127.0.0.1:9411/api/v2/spans`（`ZIPKIN_ENDPOINT` 覆盖） |
| `management.tracing.sampling.probability` | 链路采样率，默认 `1.0`（`TRACING_SAMPLING_PROBABILITY` 覆盖） |
| `logging.logstash.destination` | Logstash TCP 地址，默认 `127.0.0.1:5000`（`LOGSTASH_DESTINATION` 覆盖），由 `logback-spring.xml` 的 `springProperty` 读取 |
| `management.endpoints.web.exposure.include` | Actuator 暴露端点，10 个进程统一为 `health,info,metrics,prometheus` |
| `management.endpoint.health.probes.enabled` | 开启 `/actuator/health/liveness` 与 `/actuator/health/readiness` 探针 |
| `management.metrics.tags.application` | 指标公共标签，取 `${spring.application.name}`，Prometheus 按进程区分 |
| `mybatis-plus.configuration.log-impl` | `Slf4jImpl`：SQL 经 slf4j 输出，默认 `info` 级别不打印；排查时临时把 Mapper 包调为 `debug` |

#### 15.18.1 可观测性：指标、健康探针、调用追踪与日志采集

追踪与日志都只是旁路观测，不参与任何业务事务，也不改变领域行为：

```text
调用追踪：前端 → mall-gateway(WebFlux) → BFF → 领域服务（Feign / LoadBalancer）
          Micrometer Tracing(Brave) 自动埋点，span 上报 Zipkin

日志采集：各进程 Logback → LogstashTcpSocketAppender（JSON 行）→ Logstash TCP 5000
          → Elasticsearch 索引 mall-logs-YYYY.MM.DD → Kibana Data View mall-logs-*（时间字段 @timestamp，已设为默认）
          → 仪表板「商城日志概览」：日志级别分布（饼图）、应用日志量（表格）、日志时间趋势（按级别堆叠柱状图）
```

依赖落点：`mall-remote` 统一引入 `spring-boot-starter-actuator`、`micrometer-tracing-bridge-brave`、
`zipkin-reporter-brave`、`feign-micrometer`、`feign-hc5` 与 `logstash-logback-encoder`，依赖它的进程自动具备追踪与 JSON 日志能力；
`mall-infra` 依赖 `mall-remote`，因此各领域服务无需重复声明；两个 BFF 通过 `mall-core → mall-remote` 传递获得，**不再依赖 `mall-infra`**，
从而不引入 MyBatis-Plus / Redisson / RabbitMQ / DM8 驱动；`mall-product-service`（不依赖 `mall-infra`）与 `mall-gateway`（独立工程、WebFlux 栈）各自声明同样的依赖。

BFF 无状态化：两个 BFF 的依赖树中不再出现 `com.dameng`、`org.redisson`、`spring-boot-starter-amqp` 与 `com.baomidou`；
`mall-common` 的 `MyBatisPlusConfig`（含 `@MapperScan`）以 `@ConditionalOnClass(MybatisPlusInterceptor.class)` 守卫，
在缺少 MyBatis-Plus 的 BFF 进程中整体跳过，避免无持久层进程启动失败。`application-core.yml` 与 Nacos 侧两份 BFF 配置已移除
`datasource / data.redis / rabbitmq / mybatis-plus`，两进程以 `NACOS_ENABLED=false` 可独立启动（不连接数据库、MQ 与 Redis）。

日志配置：公共 `logback-spring.xml` 位于 `mall-remote/src/main/resources/`，classpath 中存在即被 Spring Boot 加载；
控制台保留可读文本（含 `traceId/spanId`），同时通过 `LogstashTcpSocketAppender` 输出 JSON（`app` 字段取
`spring.application.name`）。JSON 通过 `includeMdcKeyName` 只输出 `traceId`/`spanId` 两个 MDC 键，防止任意 MDC
把用户或凭据等敏感值带进 Elasticsearch。`mall-product-service` 与 `mall-gateway` 各保留一份内容一致的文件。

指标与健康探针：`mall-remote`、`mall-gateway`、`mall-product-service` 声明 `micrometer-registry-prometheus`，
10 个可运行进程统一暴露 `/actuator/health`、`/actuator/info`、`/actuator/metrics` 与 `/actuator/prometheus`，
并通过 `management.metrics.tags.application` 给全部指标打上进程名标签。探针开启
`management.endpoint.health.probes.enabled`，`/actuator/health/liveness` 只依赖 `livenessState`；
`/actuator/health/readiness` 按进程真实依赖组合：

```text
mall-user-bff / mall-admin-bff / mall-gateway      → readinessState
mall-user-service                                  → readinessState,db,redis
mall-cart-service / mall-product-service           → readinessState,db
mall-order-service / mall-payment-service
  / mall-refund-service / mall-bill-service        → readinessState,db,redis,rabbit
```

业务计数器（仅内存自增，失败分支在重抛原异常前计数，不改变异常与事务语义）：

| 计数器 | 标签 | 埋点 |
|---|---|---|
| `mall.outbox.publish` | `result=ack\|retry\|failed` | `LocalMessageServiceImpl` 的 broker ACK / 排期重试 / 重试超限 |
| `mall.order.checkout` | `result=success\|failure` | `CheckoutTxService.createOrder` 落单本地事务 |
| `mall.payment.deal` | `result=success\|duplicate` | `PaymentSuccessServiceImpl` 首次成交与重复支付冲正 |
| `mall.refund.apply` | `result=success\|failure` | `RefundInfoServiceImpl.createRefundApplication` |
| `mall.inventory.reserve` | `result=success\|insufficient\|duplicate` | `InventoryServiceImpl.reserveForOrder` |

追踪口径：`/internal/**` 的系统异常（`code >= 500`）返回 HTTP 500，Feign `ErrorDecoder` 与 `feign-micrometer`
能将其识别为失败 span；Feign 调用随 `mall-remote` 的 `feign-micrometer` 自动埋点，`spring.cloud.openfeign.client.config.<service>`
的连接/读超时即 span 内的调用预算，慢调用直接以 Zipkin 中 `httpclient` span 的 `duration` 判别，无额外本地埋点。

Logstash 管道：`backend/env/logstash/pipeline/mall-logstash.conf`（`json_lines` 输入 → Elasticsearch 输出），
容器编排在 `backend/env/docker-compose.yml`（zipkin / elasticsearch / logstash / kibana）。
Elasticsearch 以单节点、关闭安全认证运行，仅用于本地开发。

### 15.19 测试基线

后端 **216 条全绿**：

- **纯域策略**（零依赖 JUnit）：`mall-common` `CurrencyPolicyTest`（3 条 ISO 4217 币种规范化、非法币种拦截与渠道默认币种解析）、`mall-product-service` `SpuSpecPolicyTest`（6 条 SPU/属性/销售规格规范化、价格区间与上架守卫）、`mall-order-service` `SalesStatsPolicyTest`（4 条成交率/退单率/坏单率/净收入/客单价与连续月份序列口径）、`CouponPolicyTest`（7 条满减/折扣封顶、ALL/PRODUCT/CATEGORY 适用范围校验与仅适用行按比例分摊尾差）、`SeckillPolicyTest`（2 条活动时间窗与每人限购/库存校验）、`mall-payment-service` `StripeSignPolicyTest`（2 条 Stripe Webhook HMAC-SHA256 签名/重放时间窗校验与 Session ID 解析）、`PayPalAmountPolicyTest`（2 条 PayPal 金额分↔小数串换算与 token 提取）、`YunGouOsSignPolicyTest`（3 条 MD5 签名/验签与回调固定字段校验）、`YunGouOsAmountPolicyTest`（3 条 `BigDecimal` 分↔元边界换算）、`mall-refund-service` `RefundPolicyTest`（8 条尾差与防超退不变量）、`mall-bill-service` `BillBalancedRuleTest`（9 条 balanced 规则：6 条件全满足 + 禁止仅凭净额为 0 判平账）
- **领域基础设施与鉴权拦截**（Mockito mock 协作对象）：`mall-common` `FenceTokenHolderTest`（5 条 ThreadLocal 栈语义）、`AuthInterceptorTest`（4 条白名单默认拒绝、账单与渠道退款查询仅管理员、支付回调免登录）、`InternalAuthSignerTest`（1 条内部 HMAC-SHA256 签名与 ±60s 防重放）、`SecretCipherTest`（4 条 AES-256-GCM 加密/随机 IV/幂等、历史明文兼容与多密钥版本解密）；`mall-gateway` `GatewayRateLimitConfigurationTest`（5 条：IP/用户/活动三维解析、非法与过期 JWT 跳过用户维度、活动路径识别、三个 RedisRateLimiter 默认配置隔离、总开关关闭后三维 empty key）；`mall-infra` `RedissonDistributedLockTemplateTest`（6 条锁获取/释放与异常兜底）、`LocalMessageSendJobTest`（3 条域隔离锁键）、`LocalMessageServiceImplTest`（4 条指数退避、超限 FAILED 与 ACK 后 SENT）
- **应用服务状态机与访问守卫**（Mockito mock 多依赖）：`mall-product-service` `InventoryServiceImplTest`（16 条）、`mall-order-service` `SalesStatsServiceImplTest`（3 条总览聚合、连续月份补零、渠道占比、日期校验与商品排序白名单）、`CheckoutServiceImplTest`（2 条订单详情券名装配与列表批量装配无 N+1）、`CouponNotificationServiceImplTest`（4 条提醒生成、单条失败隔离、越权已读拒绝与分页/已读映射）、`OrderIdempotencyServiceTest`（12 条：缺键/超长拒绝、首次建单回写、SUCCESS 回放、PROCESSING 拒绝、FAILED CAS 重试、同键异报文拒绝、并发插入回放、已建单不置 FAILED、动作失败置 FAILED、回写失败重试并返回结果）、`mall-payment-service` `PaymentSuccessServiceImplTest`（4 条）、`PaymentChannelServiceImplTest`（4 条凭据脱敏与主密钥轮换）、`YunGouOsPayServiceImplTest`（4 条 Native 下单、回调验签与金额校验、超时防误关、渠道退款）、`StripePayServiceImplTest`（8 条 Checkout Session 下单、Apple Pay 自动复用 Stripe 密钥、支付/退款 Webhook 验签与非法签名拦截、超时过期关单、渠道退款）、`PayPalPayServiceImplTest`（6 条 Orders v2 下单、查单自动 Capture、支付/退款 Webhook 验签与拦截、Capture 退款）、`ChannelBillPullServiceImplTest`（3 条 Stripe/Apple Pay/Google Pay 钱包过滤拉单与 PayPal 支付/退款/手续费分离拉单）、`StripeChannelGatewayImplTest`（2 条从 `payment_method_details.card.wallet.type` 提取钱包类型：支付 Intent 与 expand 后的退款 payment_intent）、`OrderAccessGuardTest`（5 条支付侧订单归属校验）、`mall-user-service` `AuthServiceImplRefreshTest`（7 条，含修改密码后全设备下线）、`mall-bill-service` `BillReconcileServiceImplTest`（7 条：1:N 支付逐笔匹配、双向单边账、金额/状态差异、上海日切与 OPEN 差异防误判平账、拉单/对账混币种拒绝）、`PayoutLedgerServiceImplTest`（6 条：结算账平衡不开差异、差额开 OPEN 差异、差额消除自动核销、渠道结算单号幂等、币种不一致拒绝、汇总含手续费预期净额）、`MultiChannelAutoReconcileServiceTest`（1 条多渠道批量拉账单渠道失败隔离与不平账告警触发）
- **定时任务、Saga 定义/历史清理、CQRS 刷新、SQL 冒烟与 MQ 消费者**：`mall-order-service` `AutoReceiptSchedulerTest`（2 条单批失败隔离）、`CheckoutSagaDefinitionTest`（1 条预占前移顺序）、`SagaHistoryCleanupServiceImplTest`（4 条：空候选短路、先删状态明细再删实例、终态 CAS 数量不一致抛异常回滚、非空批次循环直到查空）、`SalesDailyStatRefreshServiceTest`（2 条 CQRS 销售日宽表锁内刷新与非法日期拦截）、`OrderMapperXmlSmokeTest`（1 条全量 MyBatis Mapper XML 解析与 DM8 方言合规校验）、`PaymentSucceededConsumerTest`（1 条已关单晚到支付及业务→去重→ACK 顺序）；`mall-cart-service` `CartServiceImplTest`（3 条批量快照、规格透传与父 SPU 下架不可售拦截）
- **架构守护**：7 个领域服务各有 `*DomainArchitectureTest`（各 2 条 ArchUnit 规则，domain 隔离 + application 不反向依赖）

前端逻辑测试 **33 条全绿**：`user-ui` 20 条（refresh-single-flight、refund-quota、auth-store、sku-spec 规格匹配、checkout-idempotency 幂等键复用/清理/存储降级）；`admin-ui` 13 条（refresh-single-flight、sales-stats 金额/比率/柱图高度与查询参数、库存 Excel AOA 校验与 Luckysheet 转换、spu-matrix 多规格矩阵生成）。

命令：

```powershell
cd backend
mvn clean test
```

用户前端：

```powershell
cd user-ui
npm run test:logic
```

管理前端：

```powershell
cd admin-ui
npm run test:logic
```

端到端冒烟（可选，需本地启动 `mall-gateway` 与各领域服务）：
`backend/scripts/e2e-smoke.ps1` 先验证网关健康检查、管理员登录、券/秒杀查询、销售统计总览与 CQRS 日宽表刷新、对账渠道与自动对账；传入 `-UserToken/-ProductId` 后追加交易闭环：领券 → 加购 → 下单 → 管理员线下标记支付成功（替代需真实签名的 Stripe/PayPal Webhook）→ 发货 → 退款申请 → 管理员受理 → 可选渠道拉单对账（`-ReconcileChannel/-ReconcileDate`）→ 交易后刷新销售统计。缺少必要参数或渠道凭据时对应步骤打印 `[SKIP]`，`-Strict` 下任何 `[SKIP]` 都视为失败；同一渠道同账单日已导入时，第 15 步查询导入批次确认后按幂等成功处理。

```powershell
cd backend/scripts
.\e2e-smoke.ps1 -AdminPassword "<管理员密码>" -UserToken $env:MALL_USER_TOKEN -ProductId 1001 -Quantity 1 -AddressId 1 -CouponTemplateId 1

# 推荐：自动注册/登录 e2e_smoke 用户，自动解析地址、商品与券模板；-Strict 下任何 SKIP 都失败
.\e2e-smoke.ps1 -AdminPassword "<管理员密码>" -Strict `
  -ReconcileChannel STRIPE -ReconcileDate (Get-Date -Format yyyy-MM-dd)
```

夜间自动冒烟（Windows 计划任务，需以管理员 PowerShell 注册一次）：
`backend/scripts/e2e-nightly.ps1` 以 `-Strict` 调用冒烟脚本（默认对账昨日 STRIPE 账单），退出码与输出写入 `backend/logs/e2e-nightly-*.log`；`register-nightly-e2e.ps1` 注册每日 02:30 的计划任务，管理员密码保存在当前用户环境变量 `MALL_ADMIN_PASSWORD`（HKCU），任务仅在用户登录且后端服务已启动时有效。

```powershell
powershell -ExecutionPolicy Bypass -File backend/scripts/register-nightly-e2e.ps1 -AdminPassword "<管理员密码>"
powershell -ExecutionPolicy Bypass -File backend/scripts/register-nightly-e2e.ps1 -Unregister
```

该链路不放入 GitHub 托管 runner：DM8 JDBC 驱动与 Nacos 达梦 Mapper 插件未纳入仓库，且 10 个 JVM 加中间件超出托管 runner 的 7GB 内存上限。已提供 `.github/workflows/e2e-self-hosted.yml` 作为流水线入口：在已初始化 DM8 多 schema 的 Windows self-hosted runner 上，通过 GitHub Actions「E2E Smoke (self-hosted) → Run workflow」手动执行同一套严格冒烟，日志以 artifact 留存。

数据库集成测试（可选，真实 DM8，默认不执行）：

- 初始化独立 schema（默认 `MALL_IT`，拒绝在 `SYSDBA` 上执行破坏性脚本）：

```powershell
$env:DM_SYSDBA_PWD = "<SYSDBA 密码>"
powershell -ExecutionPolicy Bypass -File backend/scripts/init-it-db.ps1
```

- 运行集成测试（`*IT` 由 Failsafe 在 `verify` 阶段执行，默认 `mvn test` 不会加载）：

```powershell
$env:MALL_IT_DB_URL = "jdbc:dm://127.0.0.1:5236?schema=MALL_IT"
$env:MALL_IT_DB_USER = "SYSDBA"
$env:MALL_IT_DB_PASSWORD = "<SYSDBA 密码>"
cd backend
mvn verify -Pdb-it -pl mall-product-service,mall-order-service -am
```

真实 DM8 用例共 20 条，测试数据在每个用例结束后清理：

- `mall-product-service`：`ProductStockMapperIT` 覆盖库存预占 CAS（可用转锁定、库存不足不扣减）、事务回滚与 `t_inventory_transaction.biz_no` 唯一键。
- `mall-order-service`：`CouponMapperIT` 覆盖领券配额 CAS 不超发、核销仅 UNUSED→USED、归还与到期候选排除已提醒；`CouponNotificationMapperIT` 覆盖 MERGE 一券一条、未读计数、按用户隔离已读与分页；`SeckillMapperIT` 覆盖配额 CAS 不超卖、取消回补、追加配额与限购查询；`SalesStatsMapperIT` 覆盖总览、月度、渠道/币种分组与 SKU 维度聚合。

`-pl` 指向的服务若以 `java -jar` 运行，`verify` 的 repackage 会因 Windows JAR 文件锁失败；先执行 `backend/scripts/stop-services.ps1`，测试完成后用 `backend/scripts/start-services.ps1` 恢复。

### 15.20 修改核心链路前必须掌握的规则

#### 15.20.1 订单

```text
NOTPAY 不能被无条件更新
超时关单前必须查渠道
关单（超时/取消/强制）必须同步回收 V2 状态：order_status=CLOSED、pay_status=UNPAID、fulfillment_status=CANCELLED
```

#### 15.20.2 支付

```text
业务订单允许多个支付尝试
但只允许一个有效成交（t_payment_deal）
支付成功只写成交事实并发事件，不直接改订单状态
关单前必须先查是否已成交
重复/晚到支付由退款侧消费事件冲正
```

#### 15.20.3 库存

```text
库存不足时下单整体失败
支付成功不立即 locked→sold
退款成功不自动等于回补库存
```

#### 15.20.4 退款

```text
服务端 RefundPolicy 是金额权威
受理阶段冻结额度
渠道退款只能经 PaymentChannelRefundApi
渠道退款调用不脱离状态推进的分布式锁
```

#### 15.20.5 MQ

```text
MANUAL ACK：业务 + CONSUMED 成功后才 basicAck
消费者异常必须抛出，不提前 basicNack
Retry 耗尽进入 Failure Queue
Parking Lot 不自动回灌
DB Scheduler 继续兜底
```

#### 15.20.6 DB

```text
schema.sql 是唯一结构权威
不要新建另一套最终增量脚本
```

### 15.21 文档关系

```text
README.md
  ├─ 第 1–14 章：我怎么启动、配置、使用项目？
  └─ 第 15 章：代码为什么这样组织？交易和一致性怎么实现？

AGENTS.md
  └─ 我修改代码时必须遵守什么规则？

backend/docs/*.md
  ├─ DM8 / RabbitMQ 如何部署、迁移、排障？
  ├─ SECKILL_DESIGN.md：秒杀如何设计（Redis 预扣 + MQ 异步落单，已落地）
  └─ SECKILL_SPEC.md：秒杀实施规格（需求、契约、状态机、验收用例）
```

当代码、测试和文档冲突时，以当前经过验证的实现为事实基线，并同步修正文档。
