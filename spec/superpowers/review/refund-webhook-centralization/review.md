# 退款 Webhook 统一收口 + Stripe 钱包账单取数修复 — Review

## 审查方式

- 独立只读 review（Explore 子代理），逐项核对本规格 Task 1–11 的实现。
- 全量回归：`mvn clean test`（JDK 21），**168 条全绿**，21 个模块 BUILD SUCCESS。

## 结论

**无阻断性缺陷。** 变更与规格 FR/AC 一致，领域不变量未被破坏。以下为逐项核对结果与遗留风险。

## 逐项核对

| 项目 | 结果 | 证据 |
|---|---|---|
| 支付/退款 Webhook 全部由 payment-service 接收 | ✅ | `StripePayController` / `PayPalPayController` 新增 `/refund/webhook`；`WxPayRefundNotifyController`、`YunGouOsPayController#refundNotify` 路径不变（`/api/wx-pay/refunds/notify`、`/api/yungouos-pay/refund/notify`） |
| 验签严格、失败拒绝 | ✅ | `processRefundWebhook` 缺 payload/header/secret 或验签失败均抛 `BizException`，Controller 返回 400 |
| 支付服务不写 `t_refund_*` | ✅ | 仅解析后 `ChannelRefundNotifyRelayService.relay` 写 Outbox；退款回写在 refund-service 的 `RefundChannelNotifiedConsumer` |
| Outbox 中继白名单 | ✅ | 本地 `application.yml` 与 `backend/nacos/config/mall-payment-service.yaml` 均含 `REFUND_CHANNEL_NOTIFIED`；`payment.event.topology-enabled: true` 已补齐 |
| 网关路由 | ✅ | refund-service 路由移除 `/api/wx-pay/refunds`、`/api/wx-pay/refunds/**`、`/api/yungouos-pay/refund/notify`、`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`；由 payment 通配 `/api/wx-pay/**`、`/api/yungouos-pay/**`、`/api/stripe-pay/**`、`/api/paypal-pay/**` 承接；本地 yml 与 Nacos 备份一致 |
| 鉴权白名单 | ✅ | `AuthInterceptor.isPublic` 已含四条退款回调路径，免登录 |
| 旧同步入口删除 | ✅ | 删除 refund-service 三个 controller；`PaymentChannelRefundApi` 移除 4 个 webhook 方法；`PaymentServiceFeignClient` / `PaymentInternalController` 对应端点移除；全仓无残留引用（Grep 为空） |
| MQ 拓扑 | ✅ | `PaymentEventRabbitConfig` 已声明 `payment.refund.notified.refund.queue` 及 failure/parking 与 DLX；消费顺序“业务→去重回写→basicAck”，异常上抛 Spring Retry |
| walletType 取数 | ✅ | 支付取 `payment_method_details.card.wallet.type`，退款 `expand[]=payment_intent` 后取 `payment_intent.payment_method_details.card.wallet.type`；无 `payment_method_options` 残留 |
| 钱包渠道账单过滤 | ✅ | `matchesStripeWalletChannel` 严格匹配；支付与退款两处均过滤；普通卡（walletType 空）不混入 |
| 测试基线 | ✅ | 新增 `StripeChannelGatewayImplTest`（2 条）；`ChannelBillPullServiceImplTest` 增至 3 条；README 基线更新为 168 |

## 遗留风险与限制

1. **端到端未执行（TR-10.2 / TR-10.3）**：本机 DM8(5236)/Redis(6379)/RabbitMQ(5672) 均未运行，无法重启服务验证“渠道回调 → Outbox → MQ → refund 消费 → `t_refund_*` 终态”。当前以单测、全量编译、配置审查作为证据。恢复基础设施后需补一次真实回调链路验证。
2. **Nacos 不可达**：已同步仓库内 `backend/nacos/config/*.yaml` 备份（gateway 路由、payment `relay-biz-types` 与 `topology-enabled`、refund `topology-enabled`）。Nacos 恢复后需确认配置中心实际值与备份一致，否则会覆盖本地配置。
3. **refund-service 移除微信 SDK 依赖**：`wechatpay-apache-httpclient` 已从 refund-service `pom.xml` 删除（三个 Webhook controller 删除后无引用）；`mall-infra` 的 optional 微信组件在 refund-service 通过 `@ConditionalOnClass` 跳过，不影响启动。
4. **微信路径精确拆分**：refund-service 路由保留 `/api/wx-pay/refunds`（退款申请）与 `/api/wx-pay/refunds/*/*`（旧兼容 `/refunds/{orderNo}/{reason}`），仅 `/api/wx-pay/refunds/notify`（单段）回调由 payment-service 的 `/api/wx-pay/**` 承接；已确认 `RefundApplicationController` 的申请路径不受影响。
5. **Stripe 退款跨日场景**：退款明细直接 `expand[]=payment_intent` 取钱包类型，不依赖同日支付列表映射，无跨日漏过滤风险。
