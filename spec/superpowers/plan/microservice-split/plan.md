# 微服务拆分迁移方案

> 目标：把当前 DDD 模块化单体拆为独立部署的服务。按已确认的决策，`order` / `payment` / `refund` **三个全部独立**，主要驱动力是**团队并行开发**。

## 0. 结论摘要

| 项 | 结论 |
|---|---|
| 目标形态 | 6 个领域服务 + 2 个 BFF（用户端 / 管理端）+ 1 个网关 |
| 层级拆分 | **只拆入口，不拆写权限**：管理端与用户端各自一个 BFF，写操作必须落到同一个领域服务 |
| 抽取顺序 | `BFF` → `user`（含会话，暂不含购物车）→ `product` → `cart 并入 user-service` → `payment` → `refund` → `order` → `bill`，**order 最后抽** |
| 关键前提 | 先在单体内完成"契约化"，否则抽取时会把耦合原样搬到网络上 |
| 最大代价 | 原同库事务链路改为 Saga + 事件最终一致 |
| 分布式事务 | MQ（可靠投递 / 最终一致）+ Saga（需要回滚的编排链）；**不引入 Seata AT/XA**，Saga 引擎待 DM8 适配验证后决定 |
| 幂等底线 | 任何一次用户操作最多产生一个业务结果，重试只返回原结果，不新建订单 |
| 明确不做 | 共享库直连、跨服务数据库事务、以 `select ... for update` 作为并发主方案 |

必须新增的 6 类机制：

1. **成交唯一性本地兜底**：`t_payment_deal` 的 `order_no` 唯一键（支付服务内闭环）。
2. **退款额度单一写者**：由 order 服务提供金额与分项数量的 CAS 冻结/确认/释放接口，refund 不得自行计算权威额度。
3. **库存 Saga 状态**：`t_inventory_reservation` 继续作为预占状态机，配合 order 状态与补偿任务收敛。
4. **下游自收敛兜底**：每个下游服务用自己的扫描任务向 order 查询状态后收敛，不依赖上游一次调用成功。
5. **请求幂等**：`Idempotency-Key` + 命令归属服务自己的幂等记录（下单为 `t_order_request`）+ 业务唯一键，保证"一次下单一个订单"；幂等状态不集中交给 user-service。
6. **会话治理**：双 Token + Redis 会话注册表，支持按设备查看与踢下线。

### 0.1 设计评审修正（2026-11-13）

以下五项是进入后续拆分阶段前必须满足的阻塞项，正文已按这些结论修订：

| 阻塞项 | 修正结论 | 对应章节 |
|---|---|---|
| 重复支付被唯一键冲突吞掉 | 唯一键只保证有效成交唯一；另一笔真实支付必须保留资金记录并锚定本次支付单冲正 | 4.2 |
| 本地关单绕过渠道反查 | order 只有在 payment 完成渠道查单/关单并返回可关闭结果后才能 CAS 关单 | 4.4 |
| Outbox 全局 CONSUMED 不支持多消费者 | 发布状态与消费状态分离，消费方按 `consumer + eventId` 独立去重 | 5、5.3 |
| 退款冻结缺少数量与幂等约束 | order 同时独占金额和分项数量，冻结/确认/释放按 `refundNo` 幂等 | 4.3、5.1 |
| `user + cart` 先拆形成反向依赖 | P2 先拆 user，P3 拆 product，之后再把 cart 迁入 user-service | 2、4.6、7 |

## 1. 现状基线

### 1.1 规模

| 上下文 | Java 文件 | 代码行 | 拥有表 |
|---|---:|---:|---|
| payment | 81 | 7100 | `t_payment_order`、`t_payment_info`、`t_payment_app`、`t_payment_channel` |
| refund | 58 | 4204 | `t_refund_info`、`t_refund_item`、`t_refund_order` |
| bill | 42 | 3754 | `t_bill_import`、`t_bill_record`、`t_bill_reconcile_discrepancy` |
| order | 45 | 3240 | `t_order_info`、`t_order_item`、`t_order_shipment` |
| product | 63 | 3137 | `t_product`、`t_inventory_reservation`、`t_inventory_transaction`、`t_stock_import` |
| user | 47 | 1726 | `t_user`、`t_shipping_address`、`t_region`、`t_password_reset_request` |
| shared | 36 | 1678 | `t_local_message` |
| cart | 9 | 313 | 无（Redis） |

工程基线：单模块 Maven、Spring Boot 2.3.7、Java 8、达梦 DM8 单库 22 张表、RabbitMQ 手动 ACK + Spring Retry + Failure DLQ。

### 1.2 跨上下文耦合

| 关系 | 引用次数 | 依赖的具体类型 |
|---|---:|---|
| `order → payment` | 20 | `PaymentConfigGateway`、`PaymentAppConfig`、`PayStatus` |
| `payment → order` | 22 | `OrderInfo`(11)、`OrderInfoService`(7)、`OrderStatus`、`OrderRepository` |
| `refund → order` | 18 | `OrderInfo`、`OrderItem`、`OrderInfoService`、`OrderRepository` |
| `refund → payment` | 14 | `AliPayService`、`WxPayRefundFacade`、`PayType`、`PaymentOrderRepository` |
| `payment → refund` | 13 | `ExceptionRefundService`、`RefundInfoService`、`RefundStatus` |
| `bill → payment` | 4 | `PaymentOrderRepository`、`PaymentOrder` |
| `bill → refund` | 3 | `RefundOrderRepository`、`RefundOrder` |
| `cart → product` | 2 | 商品查询 |
| `order → cart/product/user` | 2 / 11 / 2 | 下单链路 |
| `user → shared` | 24（无反向） | 共享内核 |

结论：`order ↔ payment ↔ refund` 是**三角双向环**，这是拆分成败的核心。`user`、`product`、`bill` 的耦合方向单一，先拆风险低。

### 1.3 关键耦合点（逐个文件）

- [CheckoutServiceImpl.java](../../../../backend/src/main/java/cc/ivera/order/application/impl/CheckoutServiceImpl.java)：单构造函数注入 `CartService`、`ProductRepository`、`InventoryService`、`ShippingAddressService`、`PaymentConfigGateway`，跨 5 个上下文，全部处于同一数据库事务。
- [PaymentSuccessServiceImpl.java](../../../../backend/src/main/java/cc/ivera/payment/application/impl/PaymentSuccessServiceImpl.java)：支付成功要回写订单、关闭其它支付尝试。当前依赖同库读取订单状态。
- [ExceptionRefundServiceImpl.java](../../../../backend/src/main/java/cc/ivera/refund/application/impl/ExceptionRefundServiceImpl.java)：重复支付/晚到支付的冲正入口，横跨 order 与 payment。
- [BillReconcileServiceImpl.java](../../../../backend/src/main/java/cc/ivera/bill/application/impl/BillReconcileServiceImpl.java)：直接注入 `PaymentOrderRepository`、`RefundOrderRepository` 读平台账本。

## 2. 目标拓扑

```text
   user-ui                 admin-ui
      │                       │
      └───────────┬───────────┘
             gateway :8080          CORS / 路由 / Access Token 验签
                  │
        ┌─────────┴─────────┐
   user-bff:8081        admin-bff:8082     聚合 / 鉴权 / 审计，不持有业务写权限
        └─────────┬─────────┘
                  │  /internal/**（不对网关暴露）
   ┌──────────┬───┴──────┬───────────┬───────────┬──────────┐
user:8083 product:8084 order:8085 payment:8086 refund:8087 bill:8088
                            │           │            │
                            └──── MQ ───┴───── MQ ────┘
```

| 服务 | 组成 | 端口 | 建议 owner |
|---|---|---|---|
| gateway | 路由、CORS、Access Token 验签、限流 | 8080 | 平台团队 |
| user-bff | 用户端聚合：商品浏览、购物车、下单、我的订单 | 8081 | 用户端团队 |
| admin-bff | 管理端聚合：RBAC、审批、操作审计、报表 | 8082 | 管理端团队 |
| user-service | `user` + `shared.security` + **会话**；P3 后再并入 **购物车（DB）** | 8083 | 平台团队 |
| product-service | `product`（含四桶库存与预占） | 8084 | 商品团队 |
| order-service | `order` + 履约发货 | 8085 | 交易团队（关键路径） |
| payment-service | `payment`（含渠道适配、密钥） | 8086 | 支付团队 |
| refund-service | `refund` | 8087 | 售后团队 |
| bill-service | `bill` | 8088 | 平台团队 |

关键取舍：

- **网关沿用 8080**：两个前端硬编码 `http://localhost:8080` 且无 Vite 代理，网关占 8080 可使前端零改动。
- **管理端 / 用户端只拆 BFF，不拆领域逻辑**：`admin-ui` 与 `user-ui` 的接口前缀分别是 `/admin/**` 与其它路径，网关按前缀分流。两个 BFF 各自负责 DTO 适配、权限（RBAC）、审计与聚合；**订单、退款、库存的写操作只有一份实现**，否则会出现两条写路径，直接破坏成交唯一性与防超退。若把管理端做成一套独立领域服务，是本次拆分中最危险的做法。
- **cart 最终并入 user-service 并落库，但不与 user 同期抽取**：当前 cart 依赖 `ProductQueryApi`，若先于 product 拆出会形成 `user-service → 遗留 BFF/core` 的反向依赖。P2 只拆 user，P3 product API 可用后再迁 cart，避免"购物车服务"和临时反向调用。
- **shared 不单独成服务**：`R`、异常、JWT、分布式锁、outbox 都是库，抽成 `mall-common` 供各服务依赖。

## 3. 数据所有权

**一条铁律：一张表只能有一个服务写。** 其它服务要么调 API，要么消费事件建读模型。

| 服务 | 独占写入的表 | 读取方式 |
|---|---|---|
| user | `t_user`、`t_shipping_address`、`t_region`、`t_password_reset_request`、**P3 后新增 `t_cart_item`** | 自身 + Redis 会话 |
| product | `t_product`、`t_inventory_reservation`、`t_inventory_transaction`、`t_stock_import` | 自身 |
| order | `t_order_info`、`t_order_item`、`t_order_shipment`、**新增 `t_order_request`（下单幂等与结果回放）** | 自身 + 支付/退款状态事件 |
| payment | `t_payment_order`、`t_payment_info`、`t_payment_app`、`t_payment_channel`、**新增 `t_payment_deal`** | 自身 |
| refund | `t_refund_info`、`t_refund_item`、`t_refund_order` | 自身 + order 快照 |
| bill | `t_bill_import`、`t_bill_record`、`t_bill_reconcile_discrepancy` | 消费 payment/refund 账本事件 |
| 每个服务 | 各自实例的 `t_local_message`（发布 outbox）与 `t_consumer_dedupe`（消费去重）；需要幂等的命令请求表归命令所属服务 | 自身 |

拆库分两步，不要与拆服务同批次：

1. 先做**同库不同 schema**（DM8 schema ≈ 用户），每服务独立 DB 账号与最小权限。
2. 服务稳定后再物理分离实例与连接池。

## 4. 核心链路重设计

### 4.1 下单与库存预占

现状：`CheckoutServiceImpl` 在一个事务里完成"校验购物车 → 读商品 → 扣预占 → 写订单/明细/履约单 → 写 outbox"。

目标时序：

```text
order         生成 orderNo（号段/雪花），向后兼容现有单号格式
  ├─→ user    GET  /internal/addresses/{id}         取收货地址快照
  ├─→ product GET  /internal/products/quote          取标题/单价快照
  ├─→ product POST /internal/inventory/reservations  同步预占（biz_no = ORDER:{orderNo}:{itemId}）
  │            失败 → 整个下单失败返回，不落订单
  └─→ 本地事务  写 order(WAIT_PAY) + items + shipment + outbox(OrderCreated / 延迟关单)
                失败 → 同步调 releaseReservation 补偿；补偿失败交给 product 兜底任务
```

要点：

- **预占先于落单**，保住 AGENTS.md「库存不足必须让整个下单事务失败」。
- `t_inventory_reservation` 现有 `uk_reservation_order_item` 天然做了幂等，重复预占不会多扣。
- 商品标题/单价在 order 侧存快照，避免历史订单受商品改价影响。

### 4.2 支付

现状：`PaymentSuccessServiceImpl` 在同库内校验订单、写成交、关闭其它尝试。

目标：

```text
创建支付：
  order/BFF → payment POST /internal/payments
  payment → order GET /internal/orders/{orderNo}/payable   （金额、是否可付、过期时间）
  同渠道活跃单优先复用（保持现状规则），否则新建 t_payment_order(CREATED)

支付成功（回调或主动查询）：
  payment 先按 paymentNo + channelOrderNo 定位本次支付，禁止只按 orderNo 盲查
  payment 本地事务：
    1. CAS: UPDATE t_payment_order SET status='SUCCESS', paid_time=? WHERE payment_no=? AND status IN (...)
       同一 paymentNo + channelOrderNo 重复通知直接幂等返回，不新增事件、不触发退款
    2. INSERT t_payment_deal(order_no UNIQUE, payment_no, channel, paid_amount, paid_time)
       ├─ 成功：这是首笔有效成交，关闭同订单其它活跃支付尝试，写 outbox → PaymentSucceeded
       ├─ order_no 冲突且已成交 paymentNo 相同：同笔重复通知，幂等返回
       └─ order_no 冲突且 paymentNo 不同：另一笔真实支付，保留本次支付单 SUCCESS 与资金记录，
          写 outbox → DuplicatePaymentDetected（必须携带本次 paymentNo），不得吞掉或误退原成交单
  order 消费 PaymentSucceeded（先按 consumer + eventId 去重）：
    ├─ NOTPAY：CAS 更新为 PAID，发 OrderPaid → product commit（LOCKED→COMMITTED，数量不变）+ shipment 推进
    ├─ SUCCESS：同一有效成交事件的重复投递，幂等忽略
    └─ CLOSED/CANCEL：不修改订单，发 LatePaymentArrived（携带本次 paymentNo）
```

新增表：

```sql
CREATE TABLE t_payment_deal
(
    id          BIGINT IDENTITY(1, 1) NOT NULL,
    payment_no  VARCHAR(64) NOT NULL,
    order_no    VARCHAR(50) NOT NULL,
    channel     VARCHAR(32) NOT NULL,
    paid_amount INT         NOT NULL,
    paid_time   TIMESTAMP   NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_payment_deal PRIMARY KEY (id),
    CONSTRAINT uk_payment_deal_payment UNIQUE (payment_no),
    CONSTRAINT uk_payment_deal_order UNIQUE (order_no)
);
```

**晚到支付 / 重复支付**：重复真实支付由 payment 发 `DuplicatePaymentDetected`；order 消费有效成交事件时发现订单已 `CLOSED/CANCEL`，则发 `LatePaymentArrived`。refund 服务据此建异常退款单并调 payment 执行原路冲正，必须锚定事件携带的本次 `paymentNo`，并按 `(paymentNo, refundType)` 建业务唯一约束，防止 MQ 重试造成重复退款。**冲正不改库存**（保持既有不变量）。

### 4.3 退款

现状：`RefundPolicy` 依据订单的 `paid_amount / refund_frozen_amount / refunded_amount` 计算可退额度，并同时读 `t_payment_order` 的退款字段。

目标：**额度权威下沉为 order 服务的单一写者**，refund 只做业务规则与渠道编排。

```text
申请：
  refund → order POST /internal/orders/{orderNo}/refund-freeze
           body: {refundNo, requestHash, totalAmount,
                  lines: [{orderItemId, quantity, amount}]}
           order 在同一本地事务内最终核算并 CAS 冻结订单总金额与订单明细数量：
             订单：paid_amount - refund_frozen_amount - refunded_amount >= totalAmount
             明细：可退数量 >= 本次 quantity，最后一件金额尾差按服务端规则处理
           冻结按 refundNo 幂等：同 refundNo + requestHash 返回原冻结结果；
           同 refundNo 不同 requestHash 必须拒绝，不得覆盖原冻结
           同时返回订单快照（items、金额、数量、履约/退款状态）
  refund 本地事务：写 t_refund_order(PENDING_APPROVAL) + items

审批通过：
  refund CAS 推进状态 → 调 payment POST /internal/payment-refunds（幂等键 refundNo）
  渠道成功 → refund 本地置 SUCCESS → 发 RefundSucceeded

终态结算（三处消费，各自按 consumer + eventId 去重）：
  order   : 按 refundNo CAS 结算总金额与分项数量；refunded_amount += amt;
            refund_frozen_amount -= amt; refund_status 重算，重复事件不得重复加减
  product : 按 goods_disposition 执行 sold→available / locked→lost（biz_no = REFUND:{refundNo}:{itemId}）
  payment : 分摊更新本地 payment_order 的 refunded_amount

驳回/失败：
  refund → order POST /internal/orders/{orderNo}/refund-release
           按 refundNo 幂等释放同一份金额与数量冻结；已确认结算的冻结不得再释放
```

防超退的关键约束：

- 只有 order 能加减 `refund_frozen_amount / refunded_amount` 以及订单明细的冻结/已退数量，refund 不得直接写。
- 冻结、确认、释放都以 `refundNo` 为业务幂等锚；请求体必须保存 `requestHash` 用于识别同号不同请求。
- 账实校验任务：`SUM(t_payment_order.refunded_amount) == order.refunded_amount`，不等即告警。
- 冻结后长期未决**不得自动释放**，只能告警；否则可能与渠道成功事件竞态造成超退。

### 4.4 关单

现状：`TimeoutOrderCloseScheduler` 扫库 + 延迟队列双保险。

目标：

```text
order   超时消息/扫描 → 调 payment 的渠道查单与关单命令（按 orderNo 幂等）
payment 逐个核对活跃支付尝试与渠道真实状态：
  ├─ 已支付 → 进入 4.2 支付成功统一链路，返回“已支付，不可关单”
  ├─ 未支付 → 必要时关闭渠道单与本地活跃支付尝试，返回“未支付且渠道已关闭”
  └─ 超时/状态不明 → 返回未知或抛出异常，order 不得关闭本地订单
order   仅收到“未支付且渠道已关闭”后 CAS WAIT_PAY→CLOSED → outbox OrderClosed
product 消费 OrderClosed → 释放预占 LOCKED→RELEASED（locked→available）
payment 消费 OrderClosed → 兜底关闭仍活跃的本地支付尝试（CAS）

各自的兜底（不依赖消息必达）：
  order   持续扫描超时 NOTPAY 订单，重新走上述渠道反查，绝不直接本地关单
  payment 扫超期活跃支付单 → 向 order 批量查状态 → 已关单则关闭
  product 扫 LOCKED 且 expire_time 已过 → 向 order 批量查状态 → 已关单则释放
```

渠道反查与支付成功并发时，必须以渠道关闭结果和支付成功状态机为准；尤其覆盖“查询时未支付、关渠道前又付款”的竞态。保留现有 MQ 契约：手动 ACK → 业务成功与消费去重提交 → `basicAck`，失败交给 Spring Retry，重试耗尽进 Failure Queue / Parking Lot。Topic 需按服务加前缀，例如 `order.close.delay` → `payment.order.closed`、`product.order.closed`。

### 4.5 对账

现状：`BillReconcileServiceImpl` 直接读 payment/refund 仓储。

目标：bill 改为**事件驱动的读模型**。

- payment 发 `PaymentLedgerRecorded`（含 `payment_no`、`channel_order_no`、`paid_time`、`paid_amount`）。
- refund 发 `RefundLedgerRecorded`（含 `refund_no`、`channel_refund_no`、`success_time`、`refund_amount`）。
- bill 落本地读模型，日切仍按 `Asia/Shanghai` 的 `[00:00, 次日00:00)`，按 `payment_no` 逐笔核对，**不按 `order_no` 聚合**。
- 保留双向扫描与 `balanced=true` 的严格判定（笔数、金额、净额、OPEN 差异）。
- 历史补账：payment/refund 提供分页 internal 查询 API，供 bill 初始化读模型。

### 4.6 管理端 / 用户端 BFF 拆分

现状：`AdminProductController`（14 个跨层 import）、`AdminOrderShipmentController`（15）、`ReconciliationController`（11）等管理端 Controller 与用户端 Controller 同进程、同包，鉴权依赖 `AuthInterceptor` + `AuthContext` 中的 role 判断。

目标：

- 网关按路径前缀分流：`/admin/**` → admin-bff，其余 → user-bff。
- 两个 BFF 只保留 Controller + DTO/VO + 权限、审计、聚合，**不写业务表**。
- 领域服务提供 `/internal/**` 接口，走服务间签名校验，网关禁止转发该前缀。
- 管理端独有的能力（审批、账单导入、对账）由 BFF 编排多个领域接口，不复制领域逻辑。

必须守住的边界：

- 订单状态推进、退款审批状态机仍归 order / refund 服务，admin-bff 只发命令。
- `adminResetPassword` 一类涉及会话失效的操作，必须调 user-service 的会话接口统一执行。
- BFF 中不允许出现事务注解、Mapper、Repository 注入。
- 上述“纯 BFF”是终态要求；渐进迁移期间允许 BFF 暂时承载剩余领域，避免在 P2 一次性改写全部 Controller。但每个阶段必须指定唯一的遗留领域 `/internal/**` 提供方，已拆服务不得任意回调某个 BFF 实例，网关也不得暴露该前缀。

风险：BFF 很容易长成"第二套业务逻辑"，这是拆分后最常见的腐化点，需要 code review 硬约束。

### 4.7 购物车改为数据库

现状：[CartRepositoryImpl.java](../../../../backend/src/main/java/cc/ivera/cart/infrastructure/redis/CartRepositoryImpl.java) 用 Redis Hash，key=`cart:<userId>`，field=productId，value=`quantity|selected`。跨设备不一致、无法审计、无法参与事务判断。

目标表：

```sql
CREATE TABLE t_cart_item
(
    id          BIGINT IDENTITY(1, 1) NOT NULL,
    user_id     BIGINT                      NOT NULL,
    product_id  BIGINT                      NOT NULL,
    quantity    INT                         NOT NULL,
    selected    CHAR(1) DEFAULT '1'         NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_cart_item PRIMARY KEY (id),
    CONSTRAINT uk_cart_user_product UNIQUE (user_id, product_id)
);
```

要点：

- 迁移前置：P3 product-service 已提供稳定的商品查询/报价 API；cart 迁移后只允许通过该 API 获取商品信息，不回连遗留 BFF/core。
- 领域端口 `CartRepository` 不变，只替换 infrastructure 实现，应用层零改动。
- 加购用 upsert（`MERGE INTO` 或唯一键冲突后重试），并发加购不丢数量。
- 下单按 `user_id + selected='1'` 读取，并把读到的行版本带入下单请求，避免"下单期间购物车被改"。
- 迁移：Redis 与 DB 双写 → 读切 DB → 稳定后停 Redis 写。

### 4.8 双 Token 会话治理

现状：[JwtTokenService.java](../../../../backend/src/main/java/cc/ivera/shared/security/JwtTokenService.java) 已签发带 `ver` 的 access token；[AuthServiceImpl.java](../../../../backend/src/main/java/cc/ivera/user/application/impl/AuthServiceImpl.java#L90-L115) 已实现 refresh token 一次性轮换（GET+DEL）。**缺的是按设备维度的会话可见性与精细吊销**——现在 `logout` 用 `bumpVersion`，会把该用户所有设备一起踢掉。

目标模型：

| 项 | 设计 |
|---|---|
| Access Token | JWT HS256，15–30 分钟，payload 增加 `sid`、`jti` |
| Refresh Token | 不透明随机串，7–14 天，Redis 只存 SHA-256 |
| 会话记录 | `auth:session:{sid}` → hash(uid, refreshHash, issuedAt, lastSeenAt, ip, ua, status) |
| 用户索引 | `auth:user_sessions:{uid}` → Set\<sid\> |
| 吊销 access | `auth:revoked:{jti}`，TTL = access 剩余有效期 |
| 轮换 | 用后即删旧 refresh 并发新；旧 token 再次出现判定为盗用，吊销整个 sid |
| 管理能力 | 按用户列出全部会话、踢单个设备、踢全部（保留 `tokenVersion` 作为一键全下线） |

要点：

- 会话权威在 user-service；网关只做验签 + `sid` 有效性短 TTL 本地缓存，避免每个请求都打 Redis。
- 登出、改密、管理员重置密码必须同时清理 refresh、会话记录与用户索引。
- 前端只持有 access token，refresh token 放 HttpOnly Cookie 或安全存储，避免 XSS 直接窃取。

## 5. 分布式一致性机制

| 机制 | 落地方式 |
|---|---|
| 可靠投递 | 每服务独立 `t_local_message`（outbox），与业务同事务写入 |
| 消费幂等 | 消费端 `t_consumer_dedupe(consumer, event_id)` 唯一键；业务本身再叠 `biz_no` 幂等 |
| 状态推进 | 本地 CAS 条件 UPDATE + Redisson 锁；禁止 `select ... for update` |
| 补偿 | 正向编排 + 反向补偿接口（release/close/rollback），补偿必须幂等 |
| 收敛 | 每服务自己的扫描任务，**不依赖上游重试**；单条失败只记日志 |
| 顺序 | 不依赖消息顺序；状态机对乱序事件幂等丢弃或暂存 |

不引入 Seata AT/XA。理由：现有并发权威是"锁 + CAS + 唯一键"，全局事务会与远程渠道调用（支付/退款）冲突，且长期持锁违反现有约束。需要"失败必须回滚"的链路用 Saga，需要"最终一致"的链路用 MQ，见下文。

### 5.1 幂等与重试规避

目标：**用户点一次，最多一个订单；任何重试只返回原结果。**

三层防线：

1. **客户端幂等键**：前端进入结算页时生成 `Idempotency-Key`（UUID），同一次结算的所有重试复用同一个值。
2. **服务端幂等记录**：由命令归属服务持久化，不能集中在 user-service。下单由 order 使用 `t_order_request(idem_key, user_id, api, request_hash, status, response_body, expire_at)`，唯一键 `(idem_key, user_id, api)`；首次请求置 `PROCESSING`，成功写 `SUCCESS` 并存响应体，同键同 `requestHash` 的重复请求直接回放，同键不同 `requestHash` 必须拒绝。支付、退款等需要幂等的命令也由各自服务保存请求与结果。
3. **业务唯一键兜底**：即使幂等表写入失败，也必须有数据库唯一约束挡住第二次业务写入。

| 环节 | 重复来源 | 防线 | 重复时的行为 |
|---|---|---|---|
| 提交订单 | 双击、网络重发、网关重试 | `Idempotency-Key` + order 自有 `t_order_request` 唯一键 + 订单业务唯一约束 | 同键同请求返回**同一个** orderNo（200），不返回 409；同键不同请求拒绝 |
| 库存预占 | 下单重试 | `biz_no = ORDER:{orderNo}:{itemId}` + `uk_reservation_order_item` | 幂等成功，不重复扣减 |
| 创建支付 | 重复点击支付 | 同渠道活跃单复用 + `Idempotency-Key` | 返回已有支付单 |
| 支付回调 | 渠道重复通知/另一笔真实支付 | 同 `paymentNo + channelOrderNo` 幂等；`t_payment_deal.order_no` 唯一键 + 支付单 CAS | 同笔重复通知幂等成功；不同 `paymentNo` 发重复支付事件并冲正，不得吞掉 |
| 关单 | 定时任务与 MQ 双触发 | `UPDATE ... WHERE order_status='WAIT_PAY'` | 第二次影响 0 行，安全退出 |
| 退款申请 | 重复提交 | `refundNo` 由幂等键派生 + 冻结接口按 refundNo 幂等 | 返回同一笔冻结 |
| 退款结算 | Scheduler 与 MQ 双触发 | `t_consumer_dedupe` + refund CAS | 只结算一次 |
| 对账入库 | 消息至少一次投递 | `t_consumer_dedupe(bill, eventId)` + 账本 `payment_no/refund_no` 唯一约束 | 忽略重复 |
| Saga 步骤重试 | 引擎/定时器重放 | 每个 action 以 `(sagaNo, step)` 幂等 | 不重复调用补偿 |

硬性规则：

- **禁止用"先查后插"实现幂等**，必须以唯一键或原子操作兜底。
- 网关与 Feign 只对"携带幂等键的接口"开启重试，其它 POST 一律不重试。
- 重复下单必须返回原订单而不是报错，否则前端会重新生成 orderNo，等于放行第二单。

### 5.2 分布式事务选型：MQ + Saga

分工必须清晰，避免两套状态机互相打架：

| 机制 | 负责 | 典型场景 |
|---|---|---|
| MQ（outbox + 至少一次消费） | 不需要回滚的下游同步 | 支付结果广播、订单状态同步、账本复制、对账读模型 |
| Saga（正向步骤 + 补偿接口） | 需要"失败必须回滚"的编排链 | 下单预占、支付成功后提交库存、退款结算 |

同一个业务动作只能有一个权威编排者，不允许 Saga 与 MQ 各自定义一套状态推进。

Seata Saga 评估：

| 方案 | 优点 | 代价 | 结论 |
|---|---|---|---|
| Seata Saga | 状态机定义、重试、补偿、日志开箱即用 | 状态机日志存储官方适配 MySQL/PostgreSQL/Oracle，**DM8 无官方方言**；还需验证 Seata 与 Boot 2.3.7 的兼容版本 | 先做 DM8 存储 spike，通过再采用 |
| 自研轻量 Saga | 完全可控，与现有 outbox / Scheduler 同一套运维 | 需自行实现状态表、重试与补偿调度 | **默认方案** |

自研 Saga 最小模型：

```sql
CREATE TABLE t_saga_instance
(
    id              BIGINT IDENTITY(1, 1) NOT NULL,
    saga_no         VARCHAR(64)                   NOT NULL,
    biz_no          VARCHAR(64)                   NOT NULL,
    saga_type       VARCHAR(32)                   NOT NULL,
    status          VARCHAR(16)                   NOT NULL,
    current_step    INT                           NOT NULL,
    retry_count     INT         DEFAULT 0         NOT NULL,
    next_retry_time TIMESTAMP,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_saga_instance PRIMARY KEY (id),
    CONSTRAINT uk_saga_no UNIQUE (saga_no),
    CONSTRAINT uk_saga_biz UNIQUE (saga_type, biz_no)
);
```

`uk_saga_biz` 保证同一个业务单只会启动一个 Saga；无论用哪种实现，Seata 也不提供 exactly-once，业务幂等仍按 5.1 执行。

### 5.3 事件信封与多消费者 Outbox

发布可靠性与消费完成状态必须分离，不能把当前单消费者模型的全局 `CONSUMED` 直接复制到多服务：

- 每个发布服务拥有自己的 `t_local_message`，状态只表达发布结果：`PENDING → SENT / FAILED`；broker confirm 后置 `SENT`，不再由某一个消费者把发布记录全局置为 `CONSUMED`。
- 新事件统一携带 `eventId、eventType、bizNo、occurredAt、traceId、payload`；`eventId` 全局唯一，同一业务单的不同事件不得共用一个事件标识。
- 每个消费服务使用自己的 `t_consumer_dedupe(consumer, event_id)` 唯一键，消费业务与去重记录必须在同一本地事务中提交，然后才允许 `basicAck`。
- 多消费者共享同一事件时，各自独立记录消费状态；一个消费者成功不代表其它消费者已完成。业务侧仍须保留 CAS、状态机和 `biz_no` 幂等，消费去重表不是替代品。
- 既有单消费者队列在迁移期间保持原 ACK/重试/Failure DLQ 契约；新多消费者主题启用新模型，不得通过重解释旧 `t_local_message` 行来冒充历史事件已对所有服务消费完成。

## 6. 拆分后的不变量校验清单

| 不变量 | 拆分后保障点 | 校验手段 |
|---|---|---|
| 四桶守恒 `available+locked+sold+lost=总量` | product 独占写入 | 定时核对 `SUM(LOCKED 预占) == product.locked_stock` |
| 防超卖 | product `reserveStock` 条件 UPDATE | 压测 + 预占/库存对账 |
| 支付成交唯一与异常冲正 | `t_payment_deal.order_no` 唯一键 + 本次 `paymentNo` 事件锚点 | 同笔重复通知不冲正；不同 `paymentNo` 真实重复支付必须冲正；并发回调只产生一笔有效成交 |
| 退款防超退 | order `refund-freeze` 同时 CAS 金额与分项数量，按 `refundNo + requestHash` 幂等 | 并发申请用例 + 数量/金额账实校验 + 同号不同请求拒绝 |
| 库存状态语义（支付不减量） | product `commit` 只改预占状态 | 支付后四桶快照断言 |
| 冲正不改库存 | refund 只调 product 的 disposition 接口 | 重复支付与晚到支付场景用例，冲正前后四桶快照不变 |
| 账账核对 | bill 读模型 + 双向扫描 | 构造渠道/平台单边账 |
| MQ 手动 ACK | 发布 Outbox 与消费去重分离，消费业务 + `consumer + eventId` 去重提交后才 ACK | 多消费者互不回写对方状态；消费者顺序/不 ACK/ACK 失败用例 |
| 一次下单只生成一个订单 | 幂等键 + `t_order_request` 唯一键 + 状态 CAS | 并发重复提交、超时重试用例 |
| 会话不被越权重放 | 双 Token 轮换 + sid 吊销 + 复用检测 | token 重放、跨设备踢下线用例 |

## 7. 分阶段路线

### P0 契约化单体（不改运行时，最先做）

- 新建 `mall-api-*` 模块，只放 DTO 与接口：`OrderQueryApi`、`InventoryApi`、`PaymentApi`、`RefundQuotaApi`。
- 把跨上下文直接注入改成端口调用，进程内实现保持原逻辑（等价于一次纯重构）。
- 落地确定的跨服务接口清单：

| 提供方 | 接口 | 调用方 |
|---|---|---|
| order | 订单可支付查询、退款冻结/释放/确认、订单状态批量查询 | payment、refund、product |
| product | 商品报价、预占、提交、释放、退货回库 | order、refund |
| payment | 创建支付、关闭支付、渠道退款、退款状态查询 | order、refund、bill |
| user | 地址查询 | order |

- 加 ArchUnit 测试：禁止跨上下文引用 `infrastructure`。

验收：`mvn test` 全绿；跨上下文 infrastructure 引用数为 0；所有跨上下文调用都经过接口。

### P1 网关 + 双 BFF + 双 Token 会话

- 网关按 `/admin/**` 分流到 admin-bff，其余到 user-bff；BFF 只搬 Controller/DTO/VO，领域调用走 P0 已定义的接口。
- 双 Token 会话模型上线：`sid`、会话索引、Access 吊销、按设备踢下线。
- 验收：两个前端不改代码可用；管理端与用户端的写操作只有一条领域实现；管理端可列出并踢掉指定设备会话。

### P2 user-service（暂不含购物车）

- 只拆 user + 会话 + 地址 + 区划 + 密码重置；cart 暂留遗留领域，避免在 product 尚未独立时引入 `user-service → 遗留 BFF/core` 的商品查询反向依赖。
- 明确本阶段唯一的遗留领域 `/internal/**` 提供方，供 order 等剩余上下文调用 user；不得把任意 BFF 实例当作领域服务发现地址。
- 验收：其它模块不再访问 `t_user` / `t_shipping_address`；Token 轮换、复用检测、踢设备行为不回归；购物车行为保持不变。

### P3 product-service

验收：下单链路改为 reserve API；超时释放可用；压测零超卖；四桶守恒核对通过；商品查询/报价 API 可供 cart 远程调用。

### P3.5 cart 并入 user-service 并落库

- 购物车迁入 user-service，并由 Redis 迁到 `t_cart_item`；商品列表与加购校验只调 product-service API。
- 验收：cart 不回连遗留 BFF/core；购物车跨设备一致；并发加购不丢数量；order 通过 cart 契约读取已选项。
- 实施状态（2026-11-13）：已完成。采用**一次性停机切换**，直接读写 `t_cart_item`，不保留 Redis 双写；`mall-core` 仅保留 `CartServiceRemoteAdapter`，`/api/cart` 路由与下单链路不变。

### P4 payment-service

验收：`t_payment_deal` 唯一键生效；同一 `paymentNo + channelOrderNo` 重复回调不重复成交也不触发冲正；不同 `paymentNo` 的真实重复支付只保留一笔有效成交且本次支付必被冲正；关单与支付并发不会出现“已收款却本地关单”；渠道密钥仅存在于 payment-service 配置。

- 实施状态（2026-11-13）：**P4a 已完成**。单体内部已落地 `t_payment_deal` 成交事实、`PAYMENT_SUCCEEDED` / `DUPLICATE_PAYMENT_DETECTED` / `PAYMENT_LATE_ARRIVED` 三类事件与 Outbox 投递、`t_consumer_dedupe` 跨上下文去重、订单侧消费推进与关单前成交守卫、退款侧异常支付消费，以及 `PaymentChannelRefundApi` 渠道退款反转（payment 不再引用退款表与 `RefundInfoService`）。
- 实施状态（2026-11-13）：**P4b 已完成**。支付实现物理抽取为 `mall-payment-service`（8086），新增 `mall-api-order` / `mall-api-payment` / `mall-infra` 三个共享模块；网关将 `/api/wx-pay/**`、`/api/wx-pay-v2/**`、`/api/ali-pay/**`、`/api/payment-*/**` 直连支付服务，退款通知/退款查询保留在 user-bff；payment → order 改为 `/internal/order/**` 远程契约，BFF/订单/退款/账单通过 `mall-core` 远程适配器访问 `/internal/payment/**`；支付服务不消费 MQ、不扫描 Outbox。

### P5 refund-service

验收：金额与分项数量冻结都走 order CAS；同 `refundNo + requestHash` 重试返回原结果，不同 `requestHash` 被拒绝；并发申请不超退；退货回库幂等；重复/晚到支付冲正按 `(paymentNo, refundType)` 防重。

- 实施状态（2026-11-13）：**已完成（按批准规格的范围）**。退款实现物理抽取为 `mall-refund-service`（8087），新增 `mall-api-refund`；退款申请/通知/查询、管理端退款与 `/api/order/{orderNo}/cancel` 经网关直连退款服务，其余支付路由不变；order / payment / product 分别通过 `OrderRefundRemoteAdapter`、`PaymentChannelRefundRemoteAdapter`、`RefundInventoryRemoteAdapter` 远程访问 `/internal/**`；退款冲正与退款状态同步 MQ 消费、`RefundStatusSyncScheduler` 迁入退款服务，user-bff 仅保留 Outbox 中继；`mall-core` 仅保留 `RefundLedgerRemoteAdapter`，账单通过 `/internal/refund/ledger` 读取退款账。
- 与原始设计的偏差（已随规格批准）：不实现 order 侧 `refund-freeze/refund-release + requestHash` 复合接口，继续沿用现有金额/数量 CAS 端点，`requestHash` 幂等推迟到 P6；不新增 `t_refund_*` 列/唯一键，`schema.sql` 不变。

### P6 order-service（最后）

- 引入 Saga 编排（`t_saga_instance`）与 `Idempotency-Key` 幂等；`t_order_request` 由 order 独占写入并保存响应回放，不在 user-service 建集中幂等表。
- 验收：order 不再持有任何跨上下文数据库访问；下单 Saga 的 4 条补偿路径均有测试（预占失败、落单失败、支付超时、支付成功但订单已关）；**同一 `Idempotency-Key` 并发提交 100 次只产生 1 个订单**，同键不同 `requestHash` 被拒绝。

- 实施状态（2026-11-13）：**已完成（按批准规格的范围）**。订单实现物理抽取为 `mall-order-service`（8085），`mall-core` 只保留账单核对与远程适配器；`/api/checkout/**`、`/api/order-info/**`、`/api/order/**`、`/api/admin/order/**` 经网关直连订单服务；新增 `t_order_request` 幂等表与 `t_saga_instance` 下单 Saga（`PROCESSING/SUCCEEDED/FAILED`）及 `OrderSagaRecoveryScheduler` 恢复兜底；下单 `POST /api/checkout/orders` 必须携带 `Idempotency-Key`；订单关单/支付事件消费、超时扫描与物流模拟迁入订单服务，user-bff 仅保留 Outbox 中继；支付/退款以 `ORDER_SERVICE_BASE_URL` 默认 `8085` 访问订单内部契约。
- 与原始设计的偏差（已随规格批准）：库存预占仍保留在落单本地事务内（`t_inventory_reservation.order_item_id` 非空且唯一，预占需已落库明细 id），未前置为独立补偿步骤；幂等校验放在 order-service（网关不解析业务体）；并发 100 次压测以单元测试的状态机/唯一键语义覆盖，未引入真实并发压测脚本。

### P7 bill-service

验收：bill 不直连 payment/refund 库；日切与逐笔核对结果与拆分前一致；`balanced=true` 判定未放松。

- 实施状态（2026-11-14）：**已完成（按批准规格的范围）**。账单核对实现物理抽取为 `mall-bill-service`（8088），`cc.ivera.bill.**` 与 3 个账单 Mapper XML 从 `mall-core` 迁出，`ReconciliationController` 从 admin-bff 迁入；`/api/reconciliation/**` 经网关直连账单服务且排在 `/api/admin/**` 之前；账单服务只通过 `PaymentOrderQueryApi`（`/internal/payment/orders/**`）与 `RefundLedgerQueryApi`（`/internal/refund/ledger*`）读取平台账本，不访问 `t_payment_order` / `t_refund_order`；账单服务不消费 MQ、不执行定时任务，配置 `spring.rabbitmq.listener.simple.auto-startup=false` 与 `local-message.relay-enabled=false`；`mall-core` 移除账单代码、退款账适配器与 POI 依赖，仅保留两个 BFF 使用的远程适配器与共享配置。
- 与原始设计的偏差（已随规格批准）：账单未改为事件驱动读模型，仍按日切主动调用 payment/refund 内部查询契约逐笔核对（保持 `balanced=true` 判定与历史结果一致）；`PaymentOrderQueryApi` 共 8 个查询方法，账单适配器按契约完整实现，其中 3 个方法账单当前未使用，属于已知冗余；`schema.sql` 不变。

每个阶段独立可回滚，不跨阶段回滚。

## 8. 工程改造

| 项 | 方案 |
|---|---|
| 构建 | `backend` 改为 Maven 聚合：`mall-common`、`mall-api-*`、`mall-*-bff`、`mall-*-service`、`mall-gateway` |
| 版本约束 | Spring Boot 2.3.7 对应 Spring Cloud Hoxton.SR12；若坚持 Java 8 就不要升级到 2020+ 版本 |
| 服务发现/配置 | Nacos（与 Boot 2.3 兼容的 1.x 线）或先用静态地址 + 环境变量，避免一次引入过多组件 |
| 调用 | OpenFeign + 超时策略；**仅幂等接口开启重试**；`/internal/**` 不对网关暴露 |
| 幂等 | 统一 `Idempotency-Key` 契约与校验；请求/结果记录归命令所属服务（下单为 order 的 `t_order_request`），业务侧补唯一键 |
| 分布式事务 | 自研 Saga（`t_saga_instance`）+ outbox；Seata Saga 需先验证 DM8 存储方言 |
| 内部鉴权 | 网关剥离 `/internal/**`；服务间用签名 Token 或 mTLS |
| 会话 | 双 Token；Redis 会话注册表在 user-service；网关本地缓存 `sid` 有效性 |
| 链路追踪 | Sleuth + Zipkin，traceId 透传到 MQ header |
| MQ | 每服务独立 exchange/queue/DLQ，命名 `<service>.<biz>.<action>` |
| 数据库 | 每服务独立 schema 与账号；`schema.sql` 按服务拆分为 6 份可重复执行脚本 |
| 配置项 | `application.yml` 按服务拆分；`payment.order.timeout-scan-ms` 等归属对应服务 |

前端：`user-ui`、`admin-ui` 只需保证 baseURL 仍为 `http://localhost:8080`，CORS 由网关统一处理。

## 9. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 一致性退化（重复成交/超退/超卖） | 资金与库存事故 | 唯一键 + CAS 作为最终闸门；影子双跑比对；上线前专项并发测试 |
| order 最后拆导致反复改造 | 工期失控 | P0 完成端口化，P3/P4 只替换实现不改调用方 |
| 跨服务锁失效 | 并发失控 | 锁作用域跟随数据归属；跨服务只用状态机 CAS，不跨服务加锁 |
| 消息积压 / DLQ 堆积 | 最终不一致 | 每服务独立队列 + 监控；保留 Scheduler 兜底 |
| 契约漂移 | 并行团队互相阻塞 | API 模块版本化 + 契约测试（consumer-driven） |
| DM8 多 schema 权限/连接池 | 上线故障 | 先同库分 schema 验证，再物理分离 |
| BFF 长成第二套业务逻辑 | 双写路径、状态机分叉 | BFF 禁止事务注解/Mapper；状态推进只允许调领域服务命令接口 |
| 幂等键缺失或被绕过 | 重复下单、重复退款 | 网关强制校验 `Idempotency-Key`；业务唯一键兜底；契约测试覆盖 |
| Seata Saga 在 DM8 无法持久化 | 方案返工 | 先做存储方言 spike，不通过就退回自研 Saga |
| 购物车落库后写放大 | 加购接口变慢 | 唯一键 upsert + 单用户串行化；必要时按 user_id 分片 |

回滚开关：

```yaml
split:
  payment:
    mode: mono | shadow | remote
```

`shadow` 模式下远程调用成功但结果只做比对、不落库，是每个阶段上线的必经状态。

## 10. 同步清单

代码落地时必须同步：

- `CODE_INTRO.md`：限界上下文、交易链路、MQ 拓扑、Saga 与兜底任务。
- `README.md`：多服务启动方式、端口、配置项、测试命令。
- `backend/docs/RABBITMQ_OPERATIONS.md`：新增队列、DLX、迁移与回滚步骤。
- `backend/env/sql/dm8/schema.sql`：`t_payment_deal`、`t_cart_item`、`t_order_request`、`t_saga_instance`、各服务 `t_consumer_dedupe` 与 outbox、bill 读模型表；其它命令幂等表随所属服务 schema 一并交付，不新增 user 集中幂等表。

## 11. 待决问题

1. 是否升级 Java 8 / Spring Boot 2.3.7？它直接决定 Spring Cloud 版本与网关选型。
2. 是否引入 Nacos？若不引入，服务发现先用静态地址，但配置中心仍建议尽早有。
3. `cart` 并入 user-service 已定，Redis 迁移窗口已定：**一次性停机切换**，直接读写 `t_cart_item`，不做双写灰度。
4. `order` 与履约发货是否同服务？当前 `t_order_shipment` 与订单状态机联动紧密，建议同服务。
5. bill 读模型是"全量事件复制"还是"按日拉取 API"？前者实时性好、存储成本高。
6. Seata Saga 是否值得引入？需先验证 DM8 状态机日志存储方言，以及与 Boot 2.3.7 的兼容版本。
7. Access / Refresh Token 的 TTL 取值，以及 refresh token 放 Cookie 还是请求体（影响 CSRF 策略）。
