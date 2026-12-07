# P4a 实施任务（payment 契约化与事件化）

> 规格：[spec.md](../../spec/p4-payment-service/spec.md)。按任务顺序执行；标注可并行的任务可同时开工，但同一文件不得并行修改。
> 每个任务完成后先跑该任务的定向测试，再进入下一个；T7 做全量回归。

## 依赖关系

```text
T1 ─┐
T2 ─┼─→ T3 ─┐
    ├─→ T4 ─┼─→ T7
    └─→ T5 ─┘
T6（独立）──────┘
```

- T1、T2、T6 可并行。
- T3 依赖 T1（deal 仓储）与 T2（事件）。
- T4、T5 依赖 T2；T4 的联调用例需要 T3。
- T7 依赖全部。

---

## T1 数据库与成交事实持久化

**改动文件**

- `backend/env/sql/dm8/schema.sql`
  - DROP 区：`t_payment_deal`、`t_consumer_dedupe`。
  - 新增两张表的 CREATE、COMMENT。
  - 更新 `t_local_message.biz_type` 注释（补充三种支付事件）。
- 新增 `cc.ivera.payment.domain.model.PaymentDeal`
- 新增 `cc.ivera.payment.domain.repository.PaymentDealRepository`
- 新增 `cc.ivera.payment.infrastructure.persistence.po.PaymentDealPO`
- 新增 `cc.ivera.payment.infrastructure.persistence.mapper.PaymentDealMapper`
- 新增 `cc.ivera.payment.infrastructure.persistence.converter.PaymentDealConverter`
- 新增 `cc.ivera.payment.infrastructure.persistence.repository.PaymentDealRepositoryImpl`
- 新增测试 `cc.ivera.payment.infrastructure.persistence.converter.PaymentDealConverterTest`

**完成标准**

- [x] `schema.sql` 可重复执行，全新库与存量库结构一致。
- [x] `PaymentDealRepository.insert` 唯一键冲突返回 `false`，其它异常原样抛出。
- [x] `existsByOrderNo`、`findByOrderNo`、`findByPaymentNo` 有实现。
- [x] 转换器测试通过。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=PaymentDealConverterTest test
```

---

## T2 MQ 事件基础设施

**改动文件**

- 新增 `cc.ivera.shared.domain.mq.PaymentSucceededMessage`
- 新增 `cc.ivera.shared.domain.mq.DuplicatePaymentMessage`
- 新增 `cc.ivera.shared.domain.mq.LatePaymentMessage`
- 修改 `cc.ivera.shared.domain.mq.LocalMessageBizType`（三种新类型）
- 新增 `cc.ivera.payment.infrastructure.mq.PaymentEventRabbitConfig`
- 新增 `cc.ivera.shared.domain.mq.ConsumerDedupeService`
- 新增 `cc.ivera.shared.infrastructure.mq.ConsumerDedupeServiceImpl`
- 新增 `cc.ivera.shared.infrastructure.mq.ConsumerDedupePO` / `ConsumerDedupeMapper`
- 修改 `cc.ivera.shared.infrastructure.mq.LocalMessage`（bizType 常量）
- 新增测试 `cc.ivera.payment.infrastructure.mq.PaymentEventRabbitConfigTest`

**完成标准**

- [x] 三个消息类 `implements Serializable`，字段与 spec 一致。
- [x] 三个业务队列的 DLX、routingKey、Failure 队列、Parking Lot 绑定与 spec 一致。
- [x] `ConsumerDedupeService.markConsumed` 对唯一键冲突幂等。
- [x] 拓扑测试通过。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=PaymentEventRabbitConfigTest test
```

---

## T3 支付成交改造

**改动文件**

- 修改 `cc.ivera.payment.application.impl.PaymentSuccessServiceImpl`
- 修改 `cc.ivera.payment.application.impl.PaymentOrderServiceImpl`（如仍引用 `OrderInfoService` 写接口则一并收口）
- 修改 `cc.ivera.api.order.OrderStatusCommandApi`
- 修改 `cc.ivera.order.infrastructure.gateway.OrderStatusCommandApiAdapter`（按实际类名）
- 修改 `cc.ivera.payment.application.impl.AliPayServiceImpl`、`cc.ivera.payment.application.impl.wxpay.WxPayOrderService`
  - 所有 `updateStatusByOrderNoIfStatus(orderNo, NOTPAY, CLOSED|CANCEL)` → `closeIfNotPay`
- 修改测试 `cc.ivera.payment.application.impl.PaymentSuccessServiceImplTest`

**完成标准**

- [x] 首笔成交：`markSuccess` → 插 deal → 关其它活跃支付 → 发 `PAYMENT_SUCCEEDED`，返回 `true`。
- [x] 同 `paymentNo + channelOrderNo`：返回 `false`，无事件、无 deal。
- [x] 同订单不同 `paymentNo`：本次支付单保持 `SUCCESS`，发 `DUPLICATE_PAYMENT_DETECTED`，不动原成交。
- [x] deal 冲突且 `paymentNo` 相同：幂等返回 `false`。
- [x] `PaymentSuccessServiceImpl` 不再注入/调用 `ExceptionRefundService`，不再写订单状态。
- [x] payment 包内无 `updateStatusByOrderNoIfStatus(..., CLOSED/CANCEL)` 残留。
- [x] 定向测试全绿。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=PaymentSuccessServiceImplTest test
```

---

## T4 订单侧消费、成交守卫与关单边界

**改动文件**

- 新增 `cc.ivera.order.application.OrderPaymentResult`
- 修改 `cc.ivera.order.application.OrderInfoService` / `impl.OrderInfoServiceImpl`：新增 `markPaid(String orderNo)`
- 新增 `cc.ivera.order.interfaces.mq.PaymentSucceededConsumer`
- 修改 `cc.ivera.api.payment.PaymentOrderQueryApi`、`cc.ivera.payment.infrastructure.gateway.PaymentInternalApiAdapter`：`hasSuccessfulPayment`
- 修改 `cc.ivera.order.interfaces.job.TimeoutOrderCloseScheduler`
- 修改 `cc.ivera.order.interfaces.mq.OrderCloseConsumer`
- 修改 `cc.ivera.order.application.impl.OrderInfoServiceImpl` 关闭路径：`PaymentOrderRepository` → `PaymentOrderCommandApi`
- 新增测试 `cc.ivera.order.interfaces.mq.PaymentSucceededConsumerTest`
- 更新测试 `TimeoutOrderCloseSchedulerTest`、`OrderCloseConsumerTest`

**完成标准**

- [x] 消费者顺序严格为：业务 → `ConsumerDedupeService.markConsumed` → `basicAck`。
- [x] `NOTPAY` → 支付成功并提交预占；`SUCCESS` → 幂等；`CLOSED/CANCEL` → 发 `PAYMENT_LATE_ARRIVED`；订单不存在 → 日志 + ACK。
- [x] 业务异常/去重回写异常不 ACK，异常外抛。
- [x] 关闭订单前查 `hasSuccessfulPayment`：为真 → `markPaid` 且不关单/不关渠道。
- [x] order 包不再直接依赖 `PaymentOrderRepository`。
- [x] 定向测试全绿。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=PaymentSucceededConsumerTest,TimeoutOrderCloseSchedulerTest,OrderCloseConsumerTest test
```

---

## T5 退款侧异常支付消费

**改动文件**

- 新增 `cc.ivera.refund.interfaces.mq.ExceptionPaymentRefundConsumer`
- 修改 `cc.ivera.refund.domain.repository.RefundOrderRepository`：新增 `findByPaymentNoAndApplyType`
- 修改 `cc.ivera.refund.infrastructure.persistence.repository.RefundOrderRepositoryImpl` 与对应 Mapper/XML
- 修改 `cc.ivera.refund.application.impl.ExceptionRefundServiceImpl`：冲正幂等按 `(paymentNo, applyType)`
- 新增测试 `cc.ivera.refund.interfaces.mq.ExceptionPaymentRefundConsumerTest`
- 新增测试 `cc.ivera.refund.application.impl.ExceptionRefundServiceImplTest`

**完成标准**

- [x] `DUPLICATE_PAYMENT_DETECTED` → `ExceptionRefundService.duplicatePayment(paymentNo)`。
- [x] `PAYMENT_LATE_ARRIVED` → `ExceptionRefundService.latePayment(paymentNo)`。
- [x] 同 `eventId` 重复投递直接 ACK，不再建单。
- [x] 同订单两笔不同 `paymentNo` 的异常支付各自可建冲正单。
- [x] 冲正链路不回补库存（既有行为保持）。
- [x] 定向测试全绿。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=ExceptionPaymentRefundConsumerTest,ExceptionRefundServiceImplTest test
```

---

## T6 退款渠道反转

**改动文件**

- 新增 `cc.ivera.api.payment.PaymentChannelRefundApi`
- 新增 `cc.ivera.payment.application.dto.ChannelRefundCommand`
- 新增 `cc.ivera.payment.application.dto.ChannelRefundResult`
- 新增 `cc.ivera.payment.application.dto.ChannelRefundQuery`
- 新增 `cc.ivera.payment.application.dto.ChannelRefundStatus`
- 新增 `cc.ivera.payment.application.dto.ChannelRefundSyncResult`
- 新增 `cc.ivera.payment.infrastructure.gateway.PaymentChannelRefundInternalApiAdapter`
- 修改 `cc.ivera.payment.application.AliPayService` / `impl.AliPayServiceImpl`：退款方法改为 DTO，删除 `RefundInfoService`
- 修改 `cc.ivera.payment.application.wxpay.WxPayRefundFacade` / `impl.wxpay.WxPayRefundService`：同上
- 修改 `cc.ivera.refund.application.impl.ExceptionRefundServiceImpl`
- 修改 `cc.ivera.refund.application.impl.RefundApplicationServiceImpl`
- 修改 `cc.ivera.refund.application.impl.RefundOrderServiceImpl`
- 修改 `cc.ivera.refund.application.RefundApplicationService` / impl：新增 `applyRefundSync(ChannelRefundSyncResult)`
- 修改 `mall-user-bff` 的 `cc.ivera.payment.interfaces.WxPayController`、`AliPayController`
- 更新/新增测试 `RefundOrderServiceImplTest`、`ExceptionRefundServiceImplTest`、`RefundApplicationServiceImplTest`

**完成标准**

- [x] `payment` 包内不存在 `RefundInfoService` 引用与 `t_refund_*` 写入。
- [x] refund 三个服务只通过 `PaymentChannelRefundApi` 触达渠道。
- [x] 退款成功/处理中/失败的状态回写位置与现状一致。
- [x] 微信退款通知经 `processRefundNotify` → `applyRefundSync`，不丢状态。
- [x] 控制器查询退款先读本地退款单，再查渠道。
- [x] `ContextBoundaryTest` 通过。
- [x] 定向测试全绿。

**验证**

```powershell
cd backend
mvn -pl mall-core -am -Dtest=RefundOrderServiceImplTest,ExceptionRefundServiceImplTest,RefundApplicationServiceImplTest,ContextBoundaryTest test
```

---

## T7 文档同步与全量回归

**改动文件**

- `CODE_INTRO.md`：payment 成交唯一性、`t_payment_deal`、三种支付事件、消费去重、退款渠道契约、P4a 边界。
- `README.md`：表数量、新增事件/队列、测试基线与命令（如端口无变化则不改端口）。
- `backend/docs/RABBITMQ_OPERATIONS.md`：`payment.event.*` 拓扑、Failure/Parking、迁移与回滚。
- `spec/superpowers/plan/microservice-split/plan.md`：P4 标记为 P4a 已实现、P4b 待做。
- `AGENTS.md`：表清单/测试基线/事件约束按实际结果更新。

**完成标准**

- [x] 文档与实现一致，无"计划中但未实现"的表述。
- [x] 测试数量基线更新为实际值（47 个测试类 / 248 个用例；mall-core 28/157）。

**验证**

```powershell
cd backend
mvn test
cd ..\user-ui
npm run test:logic
git diff --check
```

---

## 执行顺序建议

1. 并行启动 T1、T2、T6（文件互不重叠）。
2. T1、T2 完成后做 T3。
3. T2 完成后做 T4、T5（T4 的联调用例等 T3 完成）。
4. 全部完成后做 T7。
