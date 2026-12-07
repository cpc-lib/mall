# P4 payment-service 规格（P4a：单体内部契约化与事件化）

> 关联计划：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 4.2 / 4.4 / P4 节。
> 本次只交付 **P4a**：在现有单体进程内完成 `payment` 的边界收口（成交唯一性、事件化、退款渠道反转），使 P4b 的物理抽取只剩下"搬代码 + 换适配器"。
> 本文档是实施前的唯一决策来源；实现、测试、文档与本文不一致视为未完成。

## 1. 目标与非目标

### 1.1 目标

1. 新增 `t_payment_deal`，以 `order_no` 唯一键作为"一个业务订单只允许一笔有效成交"的最终兜底。
2. 支付成功改为 **payment 本地事务 + Outbox 事件**，payment 不再直接改订单状态、不再直接建退款单。
3. 重复支付 / 晚到支付改为事件驱动，由 refund 消费并走既有冲正链路，冲正不改库存。
4. 渠道退款调用反转为 `payment` 提供内部契约，`refund` 只管理自己的退款表；渠道密钥与验签只存在于 payment 侧。
5. 订单关单前必须确认该订单没有有效成交（`t_payment_deal`），避免"已收款却本地关单"。
6. 新增跨上下文消费去重表 `t_consumer_dedupe`，消费侧不再回写生产方的 `t_local_message`。

### 1.2 非目标（留给 P4b）

- 不新建 Maven 模块、不新增进程、不改端口。
- 不迁移支付回调 Controller 与渠道配置到独立服务（仍留在 BFF；P4b 迁入 payment-service 并由网关直连）。
- 不把 payment 对 order 的**读取/建单**调用（`OrderInfoService.createOrReuseOrder`、`getOrderByOrderNo`、`saveCodeUrl`）换成远程契约；P4a 保持进程内调用，P4b 再换 `mall-api-order`。
- 不改退款额度权威（`RefundPolicy` / order 冻结接口），该部分属于 P5。
- 不引入 Seata / XA。

## 2. 现状问题（本次必须消除）

| 位置 | 问题 | 处理 |
|---|---|---|
| [PaymentSuccessServiceImpl.java](file:///d:/release/mall/backend/mall-core/src/main/java/cc/ivera/payment/application/impl/PaymentSuccessServiceImpl.java#L73-L153) | 支付成功在同一事务中改订单状态、关闭其它支付尝试、直接调用 `ExceptionRefundService` 建冲正单 | 改为本地成交 + Outbox 事件 |
| `AliPayServiceImpl` L251/L311/L318、`WxPayOrderService` L266/L390/L422/L426 | payment 直接 CAS 订单状态为 CLOSED/CANCEL | 改调 `OrderStatusCommandApi.closeIfNotPay` |
| `WxPayRefundService` L102/L107/L111/L232/L296、`AliPayServiceImpl` L432/L437/L531 | payment 直接读写 `t_refund_*`，并用 `RefundInfo` 作为渠道入参 | 渠道接口只收发 DTO，不碰退款表 |
| `OrderInfoServiceImpl`（关闭路径） | order 直接注入 `PaymentOrderRepository.closeActiveByOrderNo` | 改调 `PaymentOrderCommandApi.closeActiveByOrderNo` |
| `ExceptionRefundServiceImpl` L136 | 冲正幂等按 `(orderNo, applyType)` 判重，同订单第二笔真实支付会被漏退 | 改按 `(paymentNo, applyType)` 判重 |
| 冲正幂等与关单兜底 | 缺少订单级成交事实 | 新增 `t_payment_deal` 并在关单前查询 |

## 3. 数据模型

### 3.1 新增表（只改 `backend/env/sql/dm8/schema.sql`）

```sql
DROP TABLE IF EXISTS t_payment_deal CASCADE;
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
COMMENT ON TABLE t_payment_deal IS '有效支付成交事实：一个业务订单只允许一笔有效成交，冲突即重复/异常支付';
COMMENT ON COLUMN t_payment_deal.payment_no IS '本次有效成交的支付单号';
COMMENT ON COLUMN t_payment_deal.order_no IS '业务订单号，唯一';
COMMENT ON COLUMN t_payment_deal.channel IS '支付渠道';
COMMENT ON COLUMN t_payment_deal.paid_amount IS '成交金额（分）';
COMMENT ON COLUMN t_payment_deal.paid_time IS '渠道支付成功时间';
```

在 DROP 区按依赖顺序补 `DROP TABLE IF EXISTS t_consumer_dedupe CASCADE;` 与 `t_payment_deal`。

### 3.2 新增消费去重表

```sql
DROP TABLE IF EXISTS t_consumer_dedupe CASCADE;
CREATE TABLE t_consumer_dedupe
(
    id          BIGINT IDENTITY(1, 1) NOT NULL,
    consumer    VARCHAR(64)  NOT NULL,
    event_id    VARCHAR(128) NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_consumer_dedupe PRIMARY KEY (id),
    CONSTRAINT uk_consumer_dedupe UNIQUE (consumer, event_id)
);
COMMENT ON TABLE t_consumer_dedupe IS '跨上下文消费去重：consumer + eventId 唯一，重复投递直接 ACK';
```

### 3.3 索引与约束

- `t_payment_deal` 的两个唯一键即查询索引，不额外建索引。
- 不修改 `t_payment_order` / `t_refund_order` 结构；`t_refund_order(payment_no, apply_type)` 的数据库唯一约束留到 P5。
- `t_local_message.biz_type` 注释补充新增类型；不新增列。

## 4. 领域与持久化改动

### 4.1 新增 payment 聚合/端口

| 类型 | 路径 | 内容 |
|---|---|---|
| 领域模型 | `cc.ivera.payment.domain.model.PaymentDeal` | `id/paymentNo/orderNo/channel/paidAmount/paidTime/createTime`，纯 POJO |
| 仓储端口 | `cc.ivera.payment.domain.repository.PaymentDealRepository` | `boolean insert(PaymentDeal)`（唯一键冲突返回 false）；`PaymentDeal findByOrderNo(String)`；`PaymentDeal findByPaymentNo(String)`；`boolean existsByOrderNo(String)` |
| PO | `cc.ivera.payment.infrastructure.persistence.po.PaymentDealPO` | `@TableName("t_payment_deal")`，继承 `BaseEntity` 的方式与现有 PO 一致 |
| Mapper | `cc.ivera.payment.infrastructure.persistence.mapper.PaymentDealMapper` | `extends BaseMapper<PaymentDealPO>` |
| Converter | `cc.ivera.payment.infrastructure.persistence.converter.PaymentDealConverter` | `toModel / toPO` |
| 仓储实现 | `cc.ivera.payment.infrastructure.persistence.repository.PaymentDealRepositoryImpl` | `insert` 捕获 `org.springframework.dao.DuplicateKeyException` 返回 false；其余异常继续抛出 |

约束：`insert` 必须在调用方事务内执行；不得吞掉非唯一键异常。

### 4.2 消费去重端口

| 类型 | 路径 | 内容 |
|---|---|---|
| 端口 | `cc.ivera.shared.domain.mq.ConsumerDedupeService` | `boolean isConsumed(String consumer, String eventId)`；`void markConsumed(String consumer, String eventId)` |
| 实现 | `cc.ivera.shared.infrastructure.mq.ConsumerDedupeServiceImpl` | `markConsumed` 捕获唯一键冲突视为已消费；查询走 Mapper |
| PO/Mapper | `cc.ivera.shared.infrastructure.mq.ConsumerDedupePO` / `ConsumerDedupeMapper` | `@TableName("t_consumer_dedupe")` |

现有 `LocalMessageService.markConsumed` 保持不动，仅供同上下文消息（ORDER_CLOSE、REFUND_SYNC）使用。

## 5. 支付成交改造

### 5.1 `PaymentSuccessServiceImpl.handlePaymentSuccess`

改为 payment 本地事务（`@Transactional`，加入调用方事务），步骤固定为：

1. `OrderInfo order = orderInfoService.getOrderByOrderNo(orderNo)`；为空抛 `BizException`（保持现状）。
2. 定位本次支付单：`findActiveByOrderNoAndChannel` → 否则 `findLatestSuccessByOrderNoAndChannel` → 否则兼容建单（保留现状逻辑与金额来源）。
3. **同笔重复通知短路**：若支付单已 `SUCCESS` 且 `channelOrderNo` 相同，返回 `false`，不写 deal、不发事件。
4. `paymentOrderRepository.markSuccess(paymentNo, channelOrderNo, paidAmount)` CAS；失败则重新加载，若已 `SUCCESS` 且 `channelOrderNo` 相同返回 `false`，否则返回 `false` 并记录告警（不抛异常，避免渠道无限重试）。
5. 组装 `PaymentDeal` 并 `paymentDealRepository.insert(deal)`：
   - 插入成功：`closeActiveByOrderNoExceptPaymentNo(orderNo, paymentNo)`；`localMessageService.saveAndPublishAfterCommit("PAYMENT_SUCCEEDED", paymentNo, new PaymentSucceededMessage(...))`；返回 `true`。
   - 唯一键冲突：`PaymentDeal existing = findByOrderNo(orderNo)`；
     - `existing.paymentNo.equals(paymentNo)`：同笔重复，返回 `false`，不发事件。
     - 否则：`saveAndPublishAfterCommit("DUPLICATE_PAYMENT_DETECTED", paymentNo, new DuplicatePaymentMessage(...))`；返回 `true`。
6. **删除**对 `orderInfoService.updateStatusByOrderNoIfStatus`、`closeActiveByOrderNoExceptPaymentNo` 之外的订单写，以及 `exceptionRefundService` 的全部调用；`OrderInfoService` 仅保留读单/兼容建单。

返回语义：`true` = 本次通知已作为有效资金事实处理（含重复支付待冲正）；`false` = 同笔重复/无需处理。调用方仍按"正常返回即 ACK"处理。

### 5.2 订单侧消费

新增 `cc.ivera.order.interfaces.mq.PaymentSucceededConsumer`，监听 `payment.succeeded.order.queue`，MANUAL ACK：

1. 反序列化 `PaymentSucceededMessage`；空消息记录日志并 ACK。
2. `consumerDedupeService.isConsumed("order.payment-succeeded", eventId)` 为真 → ACK。
3. 加载订单：
   - 不存在：`log.error` 后 ACK（poison message，不无限重试）。
   - `NOTPAY`：调用新增的 `OrderInfoService.markPaid(orderNo)`：
     - CAS `NOTPAY → SUCCESS`；
     - 成功后沿用现有 `commitReservationAfterCommit`（LOCKED→COMMITTED，数量不变）；
     - 通过 `PaymentOrderCommandApi.closeActiveByOrderNo(orderNo)` 关闭其它活跃支付尝试。
   - `SUCCESS`：幂等忽略。
   - `CLOSED` / `CANCEL`：`localMessageService.saveAndPublishAfterCommit("PAYMENT_LATE_ARRIVED", paymentNo, new LatePaymentMessage(...))`。
4. `consumerDedupeService.markConsumed("order.payment-succeeded", eventId)`。
5. `basicAck(deliveryTag, false)`；任一步异常向外抛，交由 Spring Retry 与 Failure DLQ。

`OrderInfoService` 新增方法：

```java
OrderPaymentResult markPaid(String orderNo);
```

`OrderPaymentResult` 枚举（放 `cc.ivera.order.application`）：`PAID / ALREADY_PAID / CLOSED / NOT_FOUND`。

### 5.3 关单前成交守卫

- `PaymentOrderQueryApi` 新增 `boolean hasSuccessfulPayment(String orderNo)`，由 `PaymentInternalApiAdapter` 委托 `PaymentDealRepository.existsByOrderNo`。
- `TimeoutOrderCloseScheduler` 与 `OrderCloseConsumer` 在关闭订单前先查 `hasSuccessfulPayment`：
  - 为真：调用 `OrderInfoService.markPaid(orderNo)` 并跳过关单/关渠道；
  - 为假：保持现有渠道反查 + 关单流程。
- 关单路径中原 `paymentOrderRepository.closeActiveByOrderNo` 改为 `PaymentOrderCommandApi.closeActiveByOrderNo`。

### 5.4 payment 内订单状态写收口

`AliPayServiceImpl`、`WxPayOrderService` 中所有 `orderInfoService.updateStatusByOrderNoIfStatus(orderNo, NOTPAY, CLOSED|CANCEL)` 改为：

```java
orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED /* 或 CANCEL */);
```

`OrderStatusCommandApi` 新增 `boolean closeIfNotPay(String orderNo, OrderStatus target)`，由 `OrderStatusCommandApiAdapter` 委托 `OrderInfoService.updateStatusByOrderNoIfStatus(orderNo, NOTPAY, target)`。
其余 `orderInfoService.getOrderByOrderNo / getOrderStatus / saveCodeUrl / createOrReuseOrder` 在 P4a 保留。

## 6. 事件与 MQ 拓扑（P4a）

### 6.1 消息体

放 `cc.ivera.shared.domain.mq`，均 `implements Serializable`（与现有 `OrderCloseMessage` 一致，SimpleMessageConverter 使用 Java 序列化）：

```text
PaymentSucceededMessage  { String eventId; String orderNo; String paymentNo; String channel; Integer paidAmount; Date paidTime; }
DuplicatePaymentMessage  { String eventId; String orderNo; String paymentNo; String channel; Integer paidAmount; Date paidTime; }
LatePaymentMessage       { String eventId; String orderNo; String paymentNo; String channel; Integer paidAmount; Date paidTime; }
```

`eventId` 统一使用 `paymentNo`（一个业务订单只有一笔有效成交，重复支付按本次 `paymentNo` 区分）。

### 6.2 `LocalMessageBizType` 新增

| 类型 | 负载 | exchange | routingKey |
|---|---|---|---|
| `PAYMENT_SUCCEEDED` | `PaymentSucceededMessage` | `payment.event.exchange` | `payment.succeeded` |
| `DUPLICATE_PAYMENT_DETECTED` | `DuplicatePaymentMessage` | `payment.event.exchange` | `payment.duplicate` |
| `PAYMENT_LATE_ARRIVED` | `LatePaymentMessage` | `payment.event.exchange` | `payment.late` |

### 6.3 拓扑

新增 `cc.ivera.payment.infrastructure.mq.PaymentEventRabbitConfig`：

```text
payment.event.exchange (direct, durable)
├── payment.succeeded ──→ payment.succeeded.order.queue
├── payment.duplicate ──→ payment.duplicate.refund.queue
└── payment.late      ──→ payment.late.refund.queue

三个队列统一：
x-dead-letter-exchange   = payment.event.failure.exchange
x-dead-letter-routing-key = <routingKey>.failure
payment.event.failure.exchange (direct)
├── payment.succeeded.failure → payment.succeeded.failure.queue
├── payment.duplicate.failure → payment.duplicate.failure.queue
├── payment.late.failure      → payment.late.failure.queue
└── payment.parking           → payment.event.parking.queue（无消费者）
```

消费者使用项目现有容器配置（MANUAL ACK + Spring Retry + `default-requeue-rejected=false`），不新增 `acknowledge-mode` 覆盖。

### 6.4 消费去重键

| 消费者 | consumer 常量 | eventId |
|---|---|---|
| `PaymentSucceededConsumer` | `order.payment-succeeded` | 消息 `eventId` |
| `ExceptionPaymentRefundConsumer`（duplicate） | `refund.duplicate-payment` | 消息 `eventId` |
| `ExceptionPaymentRefundConsumer`（late） | `refund.late-payment` | 消息 `eventId` |

## 7. 退款渠道反转

### 7.1 新契约

`cc.ivera.api.payment.PaymentChannelRefundApi`（P4a 放 mall-core，P4b 迁 `mall-api-payment`）：

```java
ChannelRefundResult executeRefund(ChannelRefundCommand command);
ChannelRefundStatus queryRefund(ChannelRefundQuery query);
ChannelRefundSyncResult processRefundNotify(Map<String, Object> body);
List<ChannelRefundSyncResult> queryRefundStatuses(List<ChannelRefundQuery> queries);
```

DTO 放 `cc.ivera.payment.application.dto`：

```text
ChannelRefundCommand   { refundNo, orderNo, paymentNo, channel, totalAmount, refundAmount, reason }
ChannelRefundResult    { boolean success, boolean processing, String channelRefundNo, String rawBody, String message }
ChannelRefundQuery     { refundNo, orderNo, paymentNo, channel }
ChannelRefundStatus    { String channelStatus, String channelRefundNo, String rawBody, String message }
ChannelRefundSyncResult{ refundNo, channelStatus, channelRefundNo, rawBody, successTime }
```

进程内实现 `cc.ivera.payment.infrastructure.gateway.PaymentChannelRefundInternalApiAdapter`，按 `channel` 委托 `AliPayServiceImpl` / `WxPayRefundService`。

### 7.2 payment 侧

- `AliPayServiceImpl`：删除 `RefundInfoService` 依赖；`executeRefund(ChannelRefundCommand)` 只构造并调用支付宝退款接口，返回 `ChannelRefundResult`（成功/失败均返回，不写退款表）；`queryRefund(ChannelRefundQuery)` / `queryRefundStatuses` 返回渠道状态。
- `WxPayRefundService`：删除 `RefundInfoService` 依赖；`executeRefund(ChannelRefundCommand)` 返回 `PROCESSING/FAILED`；`processRefundNotify(body)` 只解析并返回 `ChannelRefundSyncResult`；`queryRefund` / `queryRefundStatuses` 返回渠道状态。
- `WxPayRefundFacade`、`AliPayService` 的退款相关方法签名同步改为上述 DTO（支付相关方法不动）。

### 7.3 refund 侧

- `ExceptionRefundServiceImpl`、`RefundApplicationServiceImpl`、`RefundOrderServiceImpl` 注入 `PaymentChannelRefundApi`：
  - 发起：构造 `ChannelRefundCommand` → `executeRefund` → 按结果调用 `RefundInfoService.updateRefundToSuccess / updateRefundToProcessing / updateRefundToFailed`；失败时更新后抛出原 `BizException` 语义。
  - 查询：先用本地 `RefundInfoService` 取退款单，构造 `ChannelRefundQuery`，把 `ChannelRefundStatus` 转成 `RefundStatusSyncResult` 后调用 `syncRefundStatus`。
  - 通知：`WxPayController` 调 `processRefundNotify` 得到 `ChannelRefundSyncResult`，再交 `RefundApplicationService.applyRefundSync(result)`（新增应用方法，内部转 `RefundStatusSyncResult` 并复用 `syncRefundStatus`）。
- `AliPayController` 的 `queryRefund(refundNo)`、`WxPayController.queryRefund(refundNo)`：先 `RefundInfoService.getByRefundNo`，再调 `PaymentChannelRefundApi.queryRefund`，只做展示。
- `ExceptionRefundServiceImpl` 幂等查询改为 `RefundOrderRepository.findByPaymentNoAndApplyType(paymentNo, applyType)`（新增方法 + Mapper 条件查询）；`doExceptionOversoldRefund` 仍用 `findByOrderNoAndApplyType`。

## 8. 不变量与失败语义

1. `t_payment_deal.order_no` 唯一是成交唯一性的最终兜底；任何绕过它的成交写入都视为缺陷。
2. 支付通知只有"本地事务提交成功"才 ACK；CAS 失败但同笔重复返回 `false` 也属于正常 ACK。
3. 事件消费者：业务成功 → 去重回写 → `basicAck`；任一失败不 ACK，异常向外抛。
4. 冲正不改库存；`ExceptionRefundServiceImpl` 既有库存逻辑不动。
5. 关单必须先确认无有效成交；`t_payment_deal` 查询失败不得默认"无成交"，应按异常重试。
6. 渠道退款失败时先落 refund 状态再抛异常，保持现有可观测性。
7. 不引入 `select ... for update`；成交与冲正继续使用分布式锁 + CAS + 唯一键。

## 9. 测试计划

必须新增/更新（JUnit 5 + Mockito，不连真实中间件）：

| 测试类 | 覆盖点 |
|---|---|
| `mall-core/.../payment/application/impl/PaymentSuccessServiceImplTest` | 首笔成交插 deal + 发 `PAYMENT_SUCCEEDED`；同 `paymentNo+channelOrderNo` 重复通知不发事件；同订单不同 `paymentNo` 发 `DUPLICATE_PAYMENT_DETECTED`；deal 冲突同 paymentNo 幂等；CAS 失败不写 deal；不再调用 order/refund 写接口 |
| `mall-core/.../payment/infrastructure/persistence/converter/PaymentDealConverterTest`（新增） | 字段映射完整 |
| `mall-core/.../payment/infrastructure/mq/PaymentEventRabbitConfigTest`（新增） | 三个队列的 DLX/routingKey、Failure/Parking 绑定 |
| `mall-core/.../order/interfaces/mq/PaymentSucceededConsumerTest`（新增） | NOTPAY→markPaid + 去重 + ACK 顺序；SUCCESS 幂等；CLOSED→发 `PAYMENT_LATE_ARRIVED`；业务异常不 ACK 不去重；空消息 ACK |
| `mall-core/.../refund/interfaces/mq/ExceptionPaymentRefundConsumerTest`（新增） | duplicate/late 调对应服务；重复事件直接 ACK；异常不 ACK |
| `mall-core/.../order/interfaces/job/TimeoutOrderCloseSchedulerTest`、`OrderCloseConsumerTest` | 存在有效成交时改为 `markPaid` 且不关单；不存在时保持原流程 |
| `mall-core/.../refund/application/impl/RefundOrderServiceImplTest`、`RefundApplicationServiceImplTest`（新增/更新） | 渠道退款经 `PaymentChannelRefundApi`；成功/处理中/失败三种状态回写；查询结果转 `RefundStatusSyncResult` |
| `mall-core/.../refund/application/impl/ExceptionRefundServiceImplTest`（新增） | 按 `(paymentNo, applyType)` 幂等；同订单第二笔支付可冲正 |

`ContextBoundaryTest` 必须继续通过：`payment` 不得新增对 `refund.application/domain` 的依赖；`refund` 只依赖 `cc.ivera.api.payment` 与 payment DTO。

## 10. 回归与验收

```powershell
cd backend
mvn test
cd ..\user-ui
npm run test:logic
```

基线从 **41 个测试类 / 212 用例** 增加为本阶段完成后的实际数量，并同步文档。

P4a 验收：

- [ ] `t_payment_deal` 唯一键在重复/并发插入时阻止第二笔成交。
- [ ] 同一 `paymentNo + channelOrderNo` 重复回调：不新增事件、不触发冲正。
- [ ] 同订单不同 `paymentNo` 的真实重复支付：第二笔保留资金记录并触发 `DUPLICATE_PAYMENT_DETECTED`，冲正锚定本次 `paymentNo`。
- [ ] 关单前存在有效成交时改为标记已支付，不产生"已收款却本地关单"。
- [ ] `payment` 包内不再出现对 `t_order_info` / `t_refund_*` 的直接写操作。
- [ ] 渠道退款只经 `PaymentChannelRefundApi`，payment 侧无 `RefundInfoService` 依赖。
- [ ] `mvn test` 全量通过，文档（README / CODE_INTRO / RABBITMQ_OPERATIONS / 拆分计划）同步。

## 11. 回滚

- 代码回滚：恢复 `PaymentSuccessServiceImpl` 同步写订单/建冲正逻辑，停止三个新消费者（移除 `@RabbitListener` 或停用队列绑定），保留 `t_payment_deal` 与 `t_consumer_dedupe` 空表不影响旧逻辑。
- 数据回滚：新表为新增事实表，旧链路不读取；无需删表即可回滚。
- 队列回滚：先停止消费者，再删 `payment.event.*` 队列/交换机（RabbitMQ 参数不可原地修改，按 `RABBITMQ_OPERATIONS.md` 的删除重建步骤执行）。

## 12. P4b 概要（下一阶段，不在本次实施）

1. 新建 `mall-api-payment`（迁移 `PaymentOrderQueryApi/CommandApi`、`PaymentChannelRefundApi`、支付 DTO 与跨进程模型）与 `mall-payment-service`（8086）。
2. payment 包整体迁入新服务，删除 `mall-core` 中 payment 实现，仅保留 `PaymentServiceRemoteAdapter` / `PaymentChannelRefundRemoteAdapter`。
3. `mall-api-order` 提供 order 查询与状态命令契约，user-bff 过渡暴露 `/internal/orders/**`，替换 payment 对 `OrderInfoService` 的进程内调用。
4. 网关新增 `/api/wx-pay/**`、`/api/ali-pay/**`、`/api/wx-pay-v2/**`、`/api/payment-app/**`、`/api/payment-channel/**`、`/api/payment-config/**` 直连 payment-service；回调 Controller 与渠道配置迁入。
5. 五进程冒烟、并发与重复支付场景验证、文档同步。
