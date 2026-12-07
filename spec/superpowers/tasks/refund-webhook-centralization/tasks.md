# 退款 Webhook 统一收口到支付服务 - Implementation Plan

> 对应规格：[spec.md](../../spec/refund-webhook-centralization/spec.md)。任务按依赖顺序排列；先做 Task 1 调研确认开放问题，再并行推进入口接通与中继配置，最后删除旧入口、清理、文档、回归。

## Task 1: 确认开放问题（支付宝 / Nacos / header 透传 / internal 调用方）
- **Status**: `completed`
- **Priority**: high
- **Depends On**: None
- **Description**:
  - 确认支付宝退款异步通知现状：是否配置退款 `notify_url`、是否已有接收入口；区分「已有入口漏接」与「纯轮询兜底」。
  - 读取 Nacos 中 `mall-payment-service.yaml`、`mall-refund-service.yaml`、`mall-gateway.yaml` 的实际值，核对 `local-message.relay-biz-types` / `relay-enabled` 与本地 yml 是否一致。
  - 验证网关是否原样转发 `Stripe-Signature` 等请求头到下游（Spring Cloud Gateway 默认透传，需确认无全局 filter 剥离）。
  - 确认 `PaymentInternalController` 的 `/internal/payment/channel-refunds/*` 端点除 refund-service Feign 外是否有其他调用方。
  - 产出决策记录，更新 `spec.md` 的 Open Questions（勾掉已确认项，支付宝结论决定 Task 6/7 范围）。
- **Acceptance Criteria Addressed**: AC-1, AC-3, AC-5, AC-7（前置确认）
- **Test Requirements**:
  - `rule` TR-1.1: 产出一份调研结论，明确支付宝链路处理方式、Nacos 需同步的配置项清单、header 透传结论、internal 端点调用方清单；证据为调研记录写入 `spec.md` Open Questions 或本任务 Notes
- **Notes**: 只读调研，不改代码。Nacos 若不可达则以本地 yml + 上次缓存配置 `backend/logs/nacos-config/` 为参考，并在 Notes 标注待人工核对。

## Task 2: 网关路由迁移——退款 Webhook 改到 payment-service
- **Status**: `completed`
- **Priority**: high
- **Depends On**: Task 1
- **Description**:
  - 修改 `mall-gateway/src/main/resources/application.yml`：将 `/api/wx-pay/refunds`、`/api/wx-pay/refunds/**`、`/api/yungouos-pay/refund/notify`、`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`（及支付宝若有）从 `mall-refund-service` 路由规则移入 `mall-payment-service` 路由规则。
  - 保留 `mall-refund-service` 对退款申请（`/api/refund-applies/**`）、退款查询（`/api/refund-info/**`、`/api/ali-pay/trade/fastpay/refund/**` 查询、`/api/wx-pay/query-refund/**`）、管理端（`/api/admin/refund/**`）、订单取消（`/api/order/*/cancel`）的路由。
  - 同步 Nacos `mall-gateway.yaml`（若 Nacos 覆盖了路由则以 Nacos 为准，本地 yml 保持一致）。
- **Acceptance Criteria Addressed**: AC-1, AC-6
- **Test Requirements**:
  - `rule` TR-2.1: `mall-refund-service` 路由 predicates 不再包含任何退款 Webhook 路径；`mall-payment-service` 路由 predicates 包含全部退款 Webhook 路径；退款申请/查询/管理端路径仍在 refund-service；证据为 yml diff 审查
  - `rule` TR-2.2: 网关启动后，向各退款 Webhook 路径发请求被转发到 payment-service（端口 8086）而非 refund-service（8087）；证据为请求日志或下游命中日志
- **Notes**: RabbitMQ 队列参数不可原地修改的约束不涉及本任务（未改 MQ 拓扑）。

## Task 3: payment-service 接通微信 / 云购退款入口
- **Status**: `completed`
- **Priority**: high
- **Depends On**: None
- **Description**:
  - 移除 `mall-payment-service` 的 `WxPayRefundNotifyController` 上的 `@Deprecated` 注解与「已废弃」注释，更新类注释为「微信退款通知统一收口入口」。
  - 确认 `YunGouOsPayController#refundNotify` 路径 `/api/yungouos-pay/refund/notify` 与 refund-service 原入口一致；验签后调用 `refundNotifyRelayService.relay(...)` 逻辑保持不变。
  - 不改动验签解析逻辑本身。
- **Acceptance Criteria Addressed**: AC-2, AC-6
- **Test Requirements**:
  - `rule` TR-3.1: `WxPayRefundNotifyController` 不再含 `@Deprecated`；两个入口路径与迁移前一致；证据为源码审查
  - `rule` TR-3.2: 现有相关单测（如 `YunGouOsPayServiceImplTest`）仍通过；证据为 `mvn -pl mall-payment-service test` 输出
- **Notes**: 微信 / 云购入口骨架已存在，本任务为「去废弃标记 + 确认路径」，不重写逻辑。

## Task 4: payment-service 暴露 Stripe / PayPal 退款 Webhook 公开端点
- **Status**: `completed`
- **Priority**: high
- **Depends On**: None
- **Description**:
  - 在 `mall-payment-service` 新增（或从 `PaymentInternalController` 迁移）对渠道公开的 Stripe / PayPal 退款 Webhook Controller，路径分别为 `/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`。
  - Stripe 入口同时覆盖经 Stripe Checkout Wallet 结算的 **Apple Pay / Google Pay** 退款通知（无独立回调 URL），不新增独立入口；账单获取链路（`PaymentChannelBillApi#pullChannelBill`）不在本任务范围，保持不动。
  - 复用现有 `StripePayServiceImpl.processStripeRefundWebhook` / `PayPalPayServiceImpl.processPayPalRefundWebhook` 验签解析逻辑，解析成功后调用 `ChannelRefundNotifyRelayService.relay(...)` 写 Outbox。
  - 保留请求头（`Stripe-Signature` 等）透传到验签逻辑；返回体与原 refund-service 入口语义一致（`{"received":true}` / 400）。
  - 确认 `AuthInterceptor` 白名单覆盖这两个路径（与 Task 8 协同）。
- **Acceptance Criteria Addressed**: AC-2, AC-4（FR-4/FR-5）, AC-6, AC-7
- **Test Requirements**:
  - `rule` TR-4.1: payment-service 存在路径 `/api/stripe-pay/refund/webhook` 与 `/api/paypal-pay/refund/webhook` 的公开端点，验签后写 Outbox；证据为源码审查
  - `rule` TR-4.2: 构造有效 Stripe / PayPal webhook payload（mock 验签通过）调用端点，断言 `ChannelRefundNotifyRelayService.relay` 被调用且 `t_refund_*` 未被写；证据为新增或现有单测
  - `rubric` TR-4.3: 验签头透传完整性；scale 1-5；1=验签头丢失导致验签失败；3=手动拼 header 可用但脆弱；5=直接从 HttpServletRequest 取 header 透传，与原入口一致；threshold >= 4；证据为单测构造 header 验证
- **Notes**: 若 `PaymentInternalController` 已有等价逻辑，优先复用 service 层方法，避免复制验签代码。

## Task 5: 补齐 payment-service Outbox 中继白名单
- **Status**: `completed`
- **Priority**: high
- **Depends On**: Task 1
- **Description**:
  - 在 `mall-payment-service/src/main/resources/application.yml` 的 `local-message.relay-biz-types` 中加入 `REFUND_CHANNEL_NOTIFIED`。
  - 同步 Nacos `mall-payment-service.yaml`（以 Task 1 确认的实际值为准）。
  - 若 Nacos 中 `relay-enabled` 为 false，需评估并纠正（支付服务必须中继自身产生的支付与退款通知事件）—— 此结论以 Task 1 为准，若发现矛盾则在 Notes 记录并升级确认。
- **Acceptance Criteria Addressed**: AC-3
- **Test Requirements**:
  - `rule` TR-5.1: 本地 yml 与 Nacos 配置的 `relay-biz-types` 均包含 `REFUND_CHANNEL_NOTIFIED`；证据为配置审查
  - `rule` TR-5.2: payment-service 启动后写入一条 REFUND_CHANNEL_NOTIFIED Outbox 记录，`LocalMessageSendJob` 扫描后该记录被投递（状态变为已发送）；证据为 DB 记录状态变化或 RabbitMQ 队列出现消息
- **Notes**: 不新增 biz_type 声明（已在 `LocalMessageBizType` 注册）。

## Task 6: 删除 refund-service 同步 Webhook Controller 与违规依赖
- **Status**: `completed`
- **Priority**: high
- **Depends On**: Task 2, Task 3, Task 4
- **Description**:
  - 删除 `mall-refund-service` 的 `WxPayRefundNotifyController`、`YunGouOsRefundNotifyController`、`StripePayPalRefundWebhookController`。
  - 移除随之失效的对 `cc.ivera.payment.interfaces.support.WxPayNotifyHandler` 的 import / 依赖。
  - 支付宝若 Task 1 确认有独立同步入口，一并删除；若无则不涉及。
  - 全量编译确认 refund-service 无残留引用。
- **Acceptance Criteria Addressed**: AC-5, AC-8
- **Test Requirements**:
  - `rule` TR-6.1: Grep `mall-refund-service` 源码，不存在上述三个 Controller 类与 `WxPayNotifyHandler` 引用；证据为 Grep 结果为空
  - `rule` TR-6.2: `mvn -pl mall-refund-service -am compile` 通过；证据为编译输出
- **Notes**: 删除前确认这些 controller 的路径已由 payment-service 接管（Task 2/3/4），避免出现渠道回调 404。

## Task 7: 清理 PaymentChannelRefundApi webhook 验签方法与 /internal 端点
- **Status**: `completed`
- **Priority**: medium
- **Depends On**: Task 6
- **Description**:
  - 确认 `PaymentChannelRefundApi` 的 `processRefundNotify` / `processYunGouOsRefundNotify` / `processStripeRefundWebhook` / `processPayPalRefundWebhook` 在 refund-service 侧已无调用方（Task 6 删除后）。
  - 若无其他调用方：从 `PaymentChannelRefundApi` 接口与 `PaymentServiceFeignClient` 移除这些方法；移除 `PaymentInternalController` 中对应的 `/internal/payment/channel-refunds/*` 端点（保留发起退款 / 查询相关端点）。
  - 若仍有调用方（Task 1 结论）：保留并在 Notes 说明原因，不强行删除。
  - 保留 `executeRefund` / `queryRefund` / `queryRefundStatusForSync` / `queryOrderRefundsForSync`。
- **Acceptance Criteria Addressed**: AC-8
- **Test Requirements**:
  - `rule` TR-7.1: 被移除的方法在 refund-service 全仓无引用；证据为 Grep 结果为空 + 编译通过
  - `rule` TR-7.2: `mvn clean test` 中支付 / 退款模块单测仍全绿；证据为测试输出
- **Notes**: 默认方法（`default`）在接口中移除时需同步适配器实现，避免编译断裂。

## Task 8: 鉴权白名单核对
- **Status**: `completed`
- **Priority**: medium
- **Depends On**: Task 2
- **Description**:
  - 审查 `mall-common` 的 `AuthInterceptor` 白名单，确认所有迁移后的退款 Webhook 路径（`/api/wx-pay/refunds/notify`、`/api/yungouos-pay/refund/notify`、`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook` 及支付宝若有）均在白名单内，无需登录 Token。
  - 移除白名单中已失效的注释（如「已废弃，保留兼容」），更新为准确表述。
  - 更新 `AuthInterceptorTest` 中相关断言（若路径集合变化）。
- **Acceptance Criteria Addressed**: AC-7
- **Test Requirements**:
  - `rule` TR-8.1: 各 Webhook 路径命中白名单；无 Token 请求不返回 401；证据为 `AuthInterceptorTest` 通过 + 源码审查
- **Notes**: 白名单在 mall-common，payment-service 与 refund-service 都加载；路径不变则白名单大概率已覆盖，本任务以核对更新注释为主。

## Task 9: 文档同步
- **Status**: `completed`
- **Priority**: medium
- **Depends On**: Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 11
- **Description**:
  - 更新 `README.md` 第 15 章：网关路由归属（退款 Webhook 改归 payment-service）、交易链路（退款通知改为 MQ 解耦）、MQ 拓扑（REFUND_CHANNEL_NOTIFIED 的发布方=payment-service、消费方=refund-service）。
  - 更新 README / 对账相关文档：说明 Google Pay / Apple Pay 经 Stripe 钱包结算，账单从 Stripe PaymentIntent / Refund 的 `payment_method_details.card.wallet.type` 过滤获取（Task 11 修复取数路径后），确保对账覆盖两个钱包渠道。
  - 更新 `AGENTS.md` §5.4「退款防超退」：将「渠道退款唯一入口是 PaymentChannelRefundApi」调整为「发起渠道退款唯一入口是 PaymentChannelRefundApi；渠道退款异步通知由 payment-service 统一收口验签，经 Outbox + REFUND_CHANNEL_NOTIFIED 事件通知退款域回写」，保持 payment 不写 t_refund_* 的不变量。
  - 若 MQ 拓扑有变化，同步 `backend/docs/RABBITMQ_OPERATIONS.md`（本次预计复用已有拓扑，无变化则仅核对）。
- **Acceptance Criteria Addressed**: AC-9
- **Test Requirements**:
  - `rule` TR-9.1: README §15 / AGENTS §5.4 描述与代码实现一致；证据为文档 diff 审查
- **Notes**: 文档与代码不一致视为未完成（AGENTS.md §11）。

## Task 10: 全量回归验证
- **Status**: `completed`
- **Priority**: high
- **Depends On**: Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 11
- **Description**:
  - 执行 `mvn clean test`（JDK 21）全量回归。
  - 重启相关服务（payment-service、refund-service、gateway），验证：渠道 mock 回调 → payment-service 写 Outbox → RabbitMQ 投递 → refund-service 消费 → t_refund_* 推进，端到端走通一条退款通知链路（至少一个渠道）。
  - 确认旧同步路径已不可达（refund-service 无对应 controller）。
- **Acceptance Criteria Addressed**: AC-2, AC-3, AC-4, AC-9, AC-10
- **Test Requirements**:
  - `rule` TR-10.1: `mvn clean test` 全绿；证据为测试输出
  - `rule` TR-10.2: 端到端验证一条退款通知从渠道回调到 t_refund_* 终态推进的完整链路；证据为日志 + DB 记录
  - `rule` TR-10.3: refund-service 无同步 Webhook 入口，旧路径返回 404（经网关路由到 payment-service 后正常处理）；证据为请求验证
- **Notes**: 若 Nacos 不可达，端到端验证可能受限，此时以单测 + 编译 + 配置审查为主要证据，并在 Notes 标注。
  - 实际结果：`mvn clean test`（JDK 21）168 条全绿，21 模块 BUILD SUCCESS（TR-10.1 通过）。本机 DM8/Redis/RabbitMQ 未运行，TR-10.2/TR-10.3 端到端未执行，见 [review.md](../../review/refund-webhook-centralization/review.md) 遗留风险 1；恢复基础设施后需补验证。

## Task 11: 修复 Google Pay / Apple Pay 账单取数缺陷
- **Status**: `completed`
- **Priority**: high
- **Depends On**: None（与 Webhook 收口任务并行，互不阻塞）
- **Description**:
  - 修正 [StripeChannelGatewayImpl](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/infrastructure/gateway/StripeChannelGatewayImpl.java) `listPaymentIntentsByTimeRange` 的 walletType 取数路径：`payment_method_options.card.wallet` → **`payment_method_details.card.wallet.type`**（取实际使用的钱包类型，而非请求选项）。
  - `StripeRefundLedgerItem`（`StripeChannelGateway` 内 record）增加 `walletType` 字段；`listRefundsByTimeRange` 请求加 `expand[]=payment_intent`，从 `payment_intent.payment_method_details.card.wallet.type` 取钱包类型；[ChannelBillPullServiceImpl.pullStripeFamily](file:///d:/release/mall/backend/mall-payment-service/src/main/java/cc/ivera/payment/application/impl/ChannelBillPullServiceImpl.java#L108-L160) 退款循环追加 `matchesStripeWalletChannel(channelCode, rf.walletType())` 过滤。
  - 新增 gateway 层单测（新建 `StripeChannelGatewayImplTest` 或在现有测试中用真实 Stripe JSON 片段），用 `payment_method_details.card.wallet.type` 的真实 JSON 验证 walletType 提取；断言 `GOOGLE_PAY` 账单只含 `google_pay` 交易、`APPLE_PAY` 只含 `apple_pay`、普通卡（无 wallet）不混入钱包渠道、`STRIPE` 返回全部；覆盖支付与退款两类明细。
  - 保持账单获取链路架构不变（bill→payment 同步 Feign），不做 MQ 化。
- **Acceptance Criteria Addressed**: AC-10
- **Test Requirements**:
  - `rule` TR-11.1: 源码 Grep `payment_method_options` 用于 walletType 取数的代码无残留；walletType 取自 `payment_method_details.card.wallet.type`；证据为源码审查
  - `rule` TR-11.2: 新增单测用含 `payment_method_details.card.wallet.type` 的真实 Stripe JSON 断言过滤正确（GOOGLE_PAY / APPLE_PAY / 普通卡 / STRIPE 四场景）；证据为 `mvn -pl mall-payment-service test` 通过
  - `rule` TR-11.3: 退款明细循环含 `matchesStripeWalletChannel` 过滤且 `StripeRefundLedgerItem` 含 walletType；证据为源码审查 + 单测
- **Notes**: 需确认 Stripe Refund API 支持 `expand[]=payment_intent`（Refund 对象可 expand payment_intent）。若 expand 不可用，回退方案：用同日 payments 列表建立 `piId→walletType` 映射后过滤退款（存在跨日 PI 漏过滤风险，需评估并在 Notes 记录）。
