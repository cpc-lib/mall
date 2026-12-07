# 退款 Webhook 统一收口到支付服务 + Google Pay 账单取数修复 - Product Requirements Document

## Overview
- **Summary**: 将所有渠道的退款异步通知 / Webhook 统一收口到 `mall-payment-service`，由支付服务验签解析后写 Outbox、发布 RabbitMQ `REFUND_CHANNEL_NOTIFIED` 事件，`mall-refund-service` 消费事件后在分布式锁 + CAS 下幂等回写 `t_refund_*`。各渠道回调 URL 路径保持不变，渠道侧零感知。并修复调研中发现的 **Google Pay / Apple Pay 账单取数缺陷**（`walletType` 取错 Stripe 字段、退款明细未按钱包过滤），确保两个钱包渠道的支付与退款交易明细能正确获取与区分。
- **Purpose**: 消除 `mall-refund-service` 同步接收 Webhook 并 Feign 回调支付服务验签的耦合（含违规依赖支付服务内部类 `WxPayNotifyHandler`），让支付域成为渠道回调的唯一入口，退款域只负责退款状态推进，两个上下文通过 Outbox + MQ 最终一致地解耦。
- **Target Users**: 后端开发者、运维（渠道回调配置不变）。

## Goals
- 所有退款 Webhook 流量由 `mall-payment-service` 接收（网关路由迁移），退款域不再直接暴露渠道回调入口。
- 支付服务完成渠道验签 / 解析后写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`，自身不读写任何 `t_refund_*` 表。
- 退款服务只消费 `REFUND_CHANNEL_NOTIFIED` 事件推进退款终态，删除同步 Webhook Controller 与对支付服务内部类的依赖。
- 补齐 Outbox 中继白名单，使 `REFUND_CHANNEL_NOTIFIED` 能被 `LocalMessageSendJob` 可靠投递。
- 保持渠道回调 URL 路径不变；保持消费幂等、锁内推进、MANUAL ACK + Failure DLQ 契约。
- 修复 Google Pay / Apple Pay 账单取数缺陷（walletType 取错字段 + 退款明细未按钱包过滤），确保两个钱包渠道的支付与退款交易明细能正确获取与区分。

## Non-Goals
- 不改动支付成功通知链路（`/api/wx-pay/native/notify`、`/api/ali-pay/trade/notify` 等已在支付服务，本次不动）。
- 不改动「发起渠道退款」的同步链路：`refund → payment` 的 `executeRefund` / `queryRefund` 仍走 Feign，退款受理与渠道退款提交仍在同一把分布式锁内（AGENTS.md §5.4 不变量保留）。
- 不改动渠道 SDK / 签名算法本身，只迁移入口归属。
- 不做物理单端点 URL 合并（各渠道保留各自回调路径）。
- 不改动退款状态机与 `applyRefundSync` 内部逻辑。
- 不改动账单获取链路：`mall-bill-service → mall-payment-service` 的同步 Feign 拉取（`PaymentChannelBillApi#pullChannelBill`）及各渠道账单解析保持不变；不新增渠道。

## Background & Context

### 支付 Webhook 现状（已收口，本次无需改动）
各渠道**支付成功通知**已由 `mall-payment-service` 统一接收：网关路由 `/api/stripe-pay/**`、`/api/paypal-pay/**`、`/api/wx-pay/**`、`/api/ali-pay/**`、`/api/yungouos-pay/**` 中**非退款**的路径均归入 payment-service（退款路径被更具体的 refund-service 规则抢先匹配，见下文）。payment-service 验签解析后写 Outbox 发 `PAYMENT_SUCCEEDED` 事件，由 `mall-order-service` 消费推进订单——**已是目标的 MQ 解耦模式**。因此「支付与退款 Webhook 统一收口到 payment-service」中，**支付侧已达标**，本次只需将**退款 webhook** 从 `mall-refund-service` 迁移到 `mall-payment-service`，两侧即统一收口到 payment-service。

### 退款 Webhook 现状（流量走反，骨架闲置）
当前仓库已存在目标架构的代码骨架，但流量被网关导到了相反方向，导致骨架闲置：

- **网关路由** [mall-gateway/application.yml#L48-L76](file:///d:/release/mall/backend/mall-gateway/src/main/resources/application.yml#L48-L76)：`/api/wx-pay/refunds/**`、`/api/ali-pay/trade/refund/**`、`/api/ali-pay/trade/fastpay/refund/**`、`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`、`/api/yungouos-pay/refund/notify` 排在最前，路由到 `mall-refund-service`。
- **refund-service 同步接收（当前在收流量）**：
  - [refund/WxPayRefundNotifyController](file:///d:/release/mall/backend/mall-refund-service/src/main/java/cc/ivera/refund/interfaces/WxPayRefundNotifyController.java)：`/api/wx-pay/refunds/notify`，违规 import 了支付服务内部类 `cc.ivera.payment.interfaces.support.WxPayNotifyHandler`，同步 Feign 验签 + 同步 `applyRefundSync`。
  - [refund/YunGouOsRefundNotifyController](file:///d:/release/mall/backend/mall-refund-service/src/main/java/cc/ivera/refund/interfaces/YunGouOsRefundNotifyController.java)：`/api/yungouos-pay/refund/notify`，同步 Feign 验签 + 同步 `applyRefundSync`。
  - [refund/StripePayPalRefundWebhookController](file:///d:/release/mall/backend/mall-refund-service/src/main/java/cc/ivera/refund/interfaces/StripePayPalRefundWebhookController.java)：`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`，同步 Feign 验签 + 同步 `applyRefundSync`。
- **payment-service 侧已写好但收不到流量**：
  - [ChannelRefundNotifyRelayService](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/application/ChannelRefundNotifyRelayService.java)：写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`。
  - [payment/WxPayRefundNotifyController](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/interfaces/WxPayRefundNotifyController.java)：被标 `@Deprecated`，注释写「已废弃渠道，兼容保留」——与目标方向相反。
  - [payment/YunGouOsPayController#refundNotify](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/interfaces/YunGouOsPayController.java#L38-L48)。
  - Stripe / PayPal 退款解析在 [StripePayServiceImpl](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/application/impl/StripePayServiceImpl.java) / [PayPalPayServiceImpl](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/application/impl/PayPalPayServiceImpl.java)，通过 `refundNotifyRelayService.relay(...)` 写 Outbox；当前暴露在 [PaymentInternalController](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/interfaces/PaymentInternalController.java#L158-L181) 的 `/internal/**` 路径，仅供 refund-service Feign 调用，不直接对渠道。
- **refund-service 消费者已写好但闲置**：[RefundChannelNotifiedConsumer](file:///d:/release/mall/backend/mall-refund-service/src/main/java/cc/ivera/refund/interfaces/mq/RefundChannelNotifiedConsumer.java)，消费 `payment.refund.notified.refund.queue`，含 dedupe + `applyRefundSync` 双层幂等。
- **MQ 拓扑 / biz_type 已声明**：mall-infra `PaymentEventRabbitConfig`（队列 `payment.refund.notified.refund.queue` + failure queue + routing key）、`LocalMessageBizType.REFUND_CHANNEL_NOTIFIED`。
- **缺口**：[mall-payment-service/application.yml#L87-L88](file:///d:/release/mall/backend/mall-payment-service/src/main/resources/application.yml#L87-L88) 的 `local-message.relay-biz-types` 仅含 `PAYMENT_SUCCEEDED,DUPLICATE_PAYMENT_DETECTED`，**未包含 `REFUND_CHANNEL_NOTIFIED`**；Nacos 中可能还有覆盖值需同步核实。
- **支付宝现状待确认**：未找到支付宝退款异步通知的 Controller，`AliPayServiceImpl` 未见退款 `notify_url` 配置，疑似当前仅靠 `RefundStatusSyncScheduler` 轮询 `queryRefundStatusForSync` 兜底。
- **渠道与账单归属（本次范围边界）**：当前主用渠道为 **Stripe（含 Apple Pay / Google Pay 钱包）** 与 **PayPal**；微信 / 支付宝 / 云购（YunGouOS）均已 `@Deprecated`，仅保留历史订单兼容。Google Pay / Apple Pay 经 Stripe Checkout Wallet 结算，**无独立的退款回调 URL**，其退款通知走 Stripe webhook，由 FR-4 一并收口；其交易账单由 `mall-bill-service` 经 Feign 调 `mall-payment-service` 的 `PaymentChannelBillApi#pullChannelBill` 拉取，在 `ChannelBillPullServiceImpl` 中从 Stripe PaymentIntent / Refund 列表按 `walletType` 过滤获取。**账单获取的链路架构（bill→payment 同步 Feign）不在本次改造范围、不做 MQ 化**（已与用户确认），但取数逻辑存在缺陷，由 FR-14 修复（见下）。

### 发现的缺陷：Google Pay / Apple Pay 账单取数路径错误（本次修复）
调研确认当前 Google Pay / Apple Pay **支付与退款交易明细的获取逻辑存在缺陷**，是用户反复关注的根因：

1. **支付明细取错字段**：[StripeChannelGatewayImpl#L162](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/infrastructure/gateway/StripeChannelGatewayImpl.java#L162) 从 `payment_method_options.card.wallet` 取钱包类型——该字段是 Stripe 的**请求选项**（`auto`/`never`/`always`），不是实际使用的钱包。实际钱包类型在 `payment_method_details.card.wallet.type`（Stripe 官方文档确认，枚举含 `apple_pay`/`google_pay`）。后果：`matchesStripeWalletChannel` 拿到 `auto` 或 `null`，Google Pay / Apple Pay 账单要么拉空、要么混入全部 Stripe 交易。
2. **测试未覆盖取数**：[ChannelBillPullServiceImplTest](file:///d:/release/mall/backend/mall-payment-service/src/test/java/cc/ivera/payment/application/impl/ChannelBillPullServiceImplTest.java#L57-L61) 在 service 层 mock 了 `StripeChannelGateway`，硬编码 `walletType`，绕过了 gateway 层真实取数，故缺陷未被发现。
3. **退款明细未按钱包过滤**：`ChannelBillPullServiceImpl.pullStripeFamily` 的退款循环未调用 `matchesStripeWalletChannel`，且 `StripeRefundLedgerItem` 无 `walletType` 字段，导致 Google Pay / Apple Pay 账单的退款部分混入所有 Stripe 退款。

本次由 FR-14 一并修复，确保 Google Pay / Apple Pay 账单能正确获取与区分。

## Functional Requirements

- **FR-1**: 网关将全部退款 Webhook 路径改路由到 `mall-payment-service`，退款相关路径从 `mall-refund-service` 路由规则中移除（保留退款申请 / 查询 / 管理端路径仍归 refund-service）。
- **FR-2**: 微信退款通知 `/api/wx-pay/refunds/notify` 由 `mall-payment-service` 接收并验签解析，写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`；移除该 Controller 的 `@Deprecated` 标记。
- **FR-3**: 云购退款通知 `/api/yungouos-pay/refund/notify` 由 `mall-payment-service` 接收并验签解析，写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`。
- **FR-4**: Stripe 退款 Webhook `/api/stripe-pay/refund/webhook` 由 `mall-payment-service` 直接对渠道暴露（不再走 `/internal/**` + refund-service 转发），验签（含 `Stripe-Signature` 头）后写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`。经 Stripe Checkout Wallet 结算的 **Apple Pay / Google Pay** 退款通知复用此入口（无独立回调 URL），一并收口。
- **FR-5**: PayPal 退款 Webhook `/api/paypal-pay/refund/webhook` 由 `mall-payment-service` 直接对渠道暴露，验签后写 Outbox 发 `REFUND_CHANNEL_NOTIFIED`。
- **FR-6**: 支付宝退款异步通知：先确认当前是否配置了 `notify_url` 与接收入口；若存在则迁移到 `mall-payment-service` 收口；若不存在（纯轮询），保持 `RefundStatusSyncScheduler` 兜底并在文档中记录，不强行新增。
- **FR-7**: `mall-payment-service` 的 `local-message.relay-biz-types`（本地 yml 与 Nacos 配置）加入 `REFUND_CHANNEL_NOTIFIED`，使 Outbox 中继覆盖该事件。
- **FR-8**: 删除 `mall-refund-service` 中三个同步 Webhook Controller：`WxPayRefundNotifyController`、`YunGouOsRefundNotifyController`、`StripePayPalRefundWebhookController`（支付宝若确认无独立入口则不涉及）。
- **FR-9**: 移除 `mall-refund-service` 对支付服务内部类 `cc.ivera.payment.interfaces.support.WxPayNotifyHandler` 的依赖（随 FR-8 自然消除，需编译验证无残留引用）。
- **FR-10**: `PaymentChannelRefundApi` 中仅用于 webhook 验签的方法（`processRefundNotify` / `processYunGouOsRefundNotify` / `processStripeRefundWebhook` / `processPayPalRefundWebhook`）在 refund-service 侧不再被调用；保留 `executeRefund` / `queryRefund` / `queryRefundStatusForSync` / `queryOrderRefundsForSync`（发起退款与查询仍需）。内部 `/internal/**` 端点是否一并移除，以不破坏其他调用方为准。
- **FR-11**: 所有退款 Webhook 路径保持在鉴权白名单（`AuthInterceptor`）内，迁移后无需登录 Token 即可被渠道回调。
- **FR-12**: 退款域消费侧保持「业务 → 消费去重回写 → basicAck」顺序，异常继续上抛走 Spring Retry → Failure Queue；`applyRefundSync` 在 `refund:order:{refundNo}` 分布式锁 + CAS 内推进。
- **FR-13**: 同步文档：`README.md` 第 15 章（网关路由、交易链路、MQ 拓扑）、`AGENTS.md` §5.4（渠道退款入口表述）、`backend/docs/RABBITMQ_OPERATIONS.md`（若拓扑有变化）。
- **FR-14**: 修复 Google Pay / Apple Pay 账单取数缺陷（用户核心关切）：(a) `StripeChannelGatewayImpl.listPaymentIntentsByTimeRange` 的 walletType 取数路径从 `payment_method_options.card.wallet` 改为 **`payment_method_details.card.wallet.type`**；(b) 退款明细按钱包过滤——`StripeRefundLedgerItem` 增加 `walletType` 字段，`listRefundsByTimeRange` 通过 Stripe `expand[]=payment_intent` 从关联 PaymentIntent 取 `payment_method_details.card.wallet.type`，`pullStripeFamily` 退款循环追加 `matchesStripeWalletChannel` 过滤；(c) 新增 gateway 层取数单测，用真实 Stripe JSON 片段验证 walletType 提取与钱包过滤（不再仅在 service 层 mock 硬编码）。**不改变账单获取链路架构**（仍为 bill→payment 同步 Feign，不做 MQ 化）。

## Non-Functional Requirements

- **NFR-1（兼容性）**: 各渠道回调 URL 路径与请求/响应格式不变，渠道侧无需重新配置回调地址。
- **NFR-2（可靠投递）**: 支付服务 Outbox 落库成功才向渠道返回成功；落库失败抛异常由渠道重推。事件由 `LocalMessageSendJob` 可靠投递到 RabbitMQ。
- **NFR-3（消费契约）**: 维持 MANUAL ACK + Spring Retry + Failure DLQ；空/无效消息显式 ACK；不吞异常。
- **NFR-4（延迟）**: 退款通知从渠道到达至 `t_refund_*` 终态回写允许秒级异步延迟；`RefundStatusSyncScheduler` 作为最终一致性兜底保留。
- **NFR-5（领域不变量）**: 支付服务不写 `t_refund_*`；退款状态推进在锁 + fence CAS 内；不引入 `select for update`。

## Constraints
- **Technical**: 同库同 schema（DM8）；RabbitMQ MANUAL ACK + Failure DLQ 契约不可变；Nacos 配置优先级高于本地 yml，两者须同步。
- **Business**: 渠道回调 URL 不可变更（外部已配置）。
- **Dependencies**: MQ 拓扑（`PaymentEventRabbitConfig`）与 `LocalMessageBizType.REFUND_CHANNEL_NOTIFIED` 已在 mall-infra 声明，复用不新增。

## Assumptions
- `mall-payment-service` 现有 `WxPayRefundNotifyController` / `YunGouOsPayController` / `StripePayServiceImpl` / `PayPalPayServiceImpl` 的验签解析逻辑正确可用（骨架已存在，本次只接通入口与中继）。
- `mall-refund-service` 的 `RefundChannelNotifiedConsumer` 与 `applyRefundSync` 逻辑正确，本次不改动其内部。
- 网关默认透传请求头，Stripe / PayPal 验签所需 header 能到达 payment-service（实施时需验证）。
- Nacos 中 `mall-payment-service.yaml` 与 `mall-refund-service.yaml` 可能与本地 yml 不一致，实施时以 Nacos 实际值为准并同步。

## Acceptance Criteria

### AC-1: 退款 Webhook 路由到支付服务
- **Type**: `rule`
- **Given**: 网关启动并加载路由配置
- **When**: 渠道向 `/api/wx-pay/refunds/notify`、`/api/yungouos-pay/refund/notify`、`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`（及支付宝若有）发起回调
- **Then**: 请求被路由到 `mall-payment-service`，不再到达 `mall-refund-service`
- **Pass Condition**: `mall-gateway` 路由 yml 中上述路径归入 `mall-payment-service` 规则，且 `mall-refund-service` 路由规则不再包含这些 Webhook 路径；退款申请/查询/管理端路径仍归 refund-service
- **Evidence**: `mall-gateway/src/main/resources/application.yml` 路由段审查 + 网关启动后实际请求转发验证

### AC-2: 支付服务收口后写 Outbox
- **Type**: `rule`
- **Given**: 支付服务收到任一渠道退款 Webhook 且验签通过
- **When**: 解析得到含 `refundNo` 的 `ChannelRefundSyncResult`
- **Then**: 调用 `ChannelRefundNotifyRelayService.relay(...)` 写入 `t_local_message`（biz_type=`REFUND_CHANNEL_NOTIFIED`），不写任何 `t_refund_*` 表
- **Pass Condition**: 模拟渠道回调后，`t_local_message` 出现对应 biz_type 记录；`t_refund_info` / `t_refund_order` 未被支付服务直接修改
- **Evidence**: 单测（`ChannelRefundNotifyRelayService` 写库断言）+ 集成验证 DB 记录

### AC-3: REFUND_CHANNEL_NOTIFIED 被中继到 RabbitMQ
- **Type**: `rule`
- **Given**: `t_local_message` 存在 biz_type=`REFUND_CHANNEL_NOTIFIED` 的待投递记录
- **When**: `mall-payment-service` 的 `LocalMessageSendJob` 扫描执行
- **Then**: 消息发布到 `payment.refund.notified` 路由键，进入 `payment.refund.notified.refund.queue`
- **Pass Condition**: `mall-payment-service` 的 `local-message.relay-biz-types` 包含 `REFUND_CHANNEL_NOTIFIED`（本地 yml 与 Nacos 均生效）；实际消息出现在队列中
- **Evidence**: yml / Nacos 配置审查 + RabbitMQ 管理台或消费日志确认

### AC-4: 退款服务消费并幂等推进
- **Type**: `rule`
- **Given**: 队列中存在 `REFUND_CHANNEL_NOTIFIED` 消息
- **When**: `mall-refund-service` 的 `RefundChannelNotifiedConsumer` 消费
- **Then**: 在 `refund:order:{refundNo}` 锁 + CAS 下调用 `applyRefundSync` 推进 `t_refund_*`，然后 markConsumed + basicAck；重复消息被 dedupe 忽略
- **Pass Condition**: 同一 eventId 重复投递不产生重复状态推进；消费失败走 Failure Queue
- **Evidence**: 现有 `RefundChannelNotifiedConsumer` 逻辑审查 + 重复投递单测（若已有则复用）

### AC-5: 退款服务不再同步接收 Webhook
- **Type**: `rule`
- **Given**: 代码变更完成并编译通过
- **When**: 检查 `mall-refund-service` 源码
- **Then**: 不存在 `WxPayRefundNotifyController` / `YunGouOsRefundNotifyController` / `StripePayPalRefundWebhookController`；不存在对 `cc.ivera.payment.interfaces.support.WxPayNotifyHandler` 的引用
- **Pass Condition**: Grep 全仓库 refund-service 无上述类与 import
- **Evidence**: Grep 结果 + `mvn clean test` 编译通过

### AC-6: 渠道回调 URL 不变
- **Type**: `rule`
- **Given**: 迁移完成
- **When**: 对比迁移前后各渠道回调路径
- **Then**: 微信 / 云购 / Stripe / PayPal / 支付宝（若有）的回调 URL 路径与请求响应格式完全不变
- **Pass Condition**: 各 Controller `@PostMapping` 路径与迁移前一致；渠道侧 mock 回调返回与迁移前语义相同
- **Evidence**: Controller 路径审查 + 渠道回调联调或 mock 验证

### AC-7: 鉴权白名单覆盖
- **Type**: `rule`
- **Given**: 渠道回调不带登录 Token
- **When**: 请求到达
- **Then**: 所有退款 Webhook 路径命中 `AuthInterceptor` 白名单，不被拦截
- **Pass Condition**: `AuthInterceptor` 白名单包含全部迁移后的 Webhook 路径；无 Token 回调返回成功而非 401
- **Evidence**: `AuthInterceptor` 源码审查 + 无 Token 请求验证

### AC-8: 领域不变量与依赖方向
- **Type**: `rubric`
- **Dimension**: 跨上下文依赖方向与领域边界正确性
- **Scale**: 1-5
- **Anchors**: 1 = refund-service 仍依赖 payment-service 内部类或仍直接处理渠道验签；3 = 入口已迁移但残留无用 Feign / internal 端点；5 = 退款域只消费事件与发起退款查询，支付域只验签写 Outbox，无跨上下文内部类引用，`t_refund_*` 仅退款域写入
- **Pass Threshold**: >= 4
- **Evidence**: 依赖审查（Grep import / Feign 调用方）+ 编译验证

### AC-9: 测试与文档
- **Type**: `rule`
- **Given**: 变更完成
- **When**: 执行回归并检查文档
- **Then**: `mvn clean test` 全绿；`README.md` §15 与 `AGENTS.md` §5.4 同步更新；受影响前端无需改动
- **Pass Condition**: 测试全绿；文档与代码一致
- **Evidence**: `mvn clean test` 输出 + 文档 diff 审查

### AC-10: Google Pay / Apple Pay 账单正确获取与区分
- **Type**: `rule`
- **Given**: Stripe 返回的 PaymentIntents / Refunds 中含 `payment_method_details.card.wallet.type` = `google_pay` / `apple_pay` 的交易，也含普通卡（无 wallet）交易
- **When**: bill-service 调 `pullChannelBill("GOOGLE_PAY", date)` 与 `pullChannelBill("APPLE_PAY", date)`
- **Then**: 支付明细仅含 `wallet.type` 匹配对应渠道的 succeeded 交易；退款明细同样按钱包过滤；普通卡交易不混入对应渠道账单；`STRIPE` 渠道仍返回全部交易
- **Pass Condition**: 新增单测用真实 Stripe JSON 片段断言过滤正确；源码 `walletType` 取自 `payment_method_details.card.wallet.type`（Grep 验证不再取 `payment_method_options.card.wallet`）；`pullStripeFamily` 退款循环含 `matchesStripeWalletChannel` 过滤
- **Evidence**: 新增单测源码 + `mvn test` 输出 + 源码审查

## Open Questions
- [x] **支付宝退款异步通知现状**（Task 1 确认）：`AliPayServiceImpl` 仅配置了**支付**的 `alipayNotifyUrl`，未配置退款 `notify_url`，全仓无支付宝退款异步通知 Controller。结论：当前靠 `RefundStatusSyncScheduler` 轮询 `queryRefundStatusForSync` 兜底，FR-6 保持现状、文档记录，不强行新增 webhook。
- [x] **Nacos 实际配置**（Task 1 确认）：Nacos 当前不可达（`optional:nacos:` import 跳过，本地 yml 生效）。本地 `mall-payment-service/application.yml`：`relay-enabled=true`、`relay-biz-types=PAYMENT_SUCCEEDED,DUPLICATE_PAYMENT_DETECTED`（缺 `REFUND_CHANNEL_NOTIFIED`）。**隐患**：Nacos 缓存 `mall-payment-service.yaml` 为 `relay-enabled=false` 且无 `relay-biz-types`，若 Nacos 恢复将覆盖本地、关闭中继。Task 5 改本地 yml 后，待 Nacos 恢复需人工同步纠正（relay-enabled=true + biz-types 含 REFUND_CHANNEL_NOTIFIED）。
- [x] **Stripe / PayPal 请求头透传**（Task 1 确认）：网关 yml 无自定义 filter 剥离 header，Spring Cloud Gateway 默认透传请求头，无需额外配置。Task 4 实施时用单测构造 `Stripe-Signature` 头验证透传。
- [x] **`/internal/**` 端点清理范围**（Task 1 确认）：`/internal/payment/channel-refunds/*` 的唯一调用方是 `mall-refund-service` 的 `PaymentServiceFeignClient`。Task 6 删除同步 controller 后无其他调用方，Task 7 可安全移除对应端点与 `PaymentChannelRefundApi` 的 webhook 验签方法。
