# P4b payment 物理抽取规格（mall-payment-service）

> 关联计划：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 4.2 / 4.4 / P4 节。
> 前置：[P4a spec](../p4-payment-service/spec.md) 已全部落地。本规格只做 P4b：把 `payment` 上下文从单体进程搬到独立服务，不改数据库结构。
> 本文档是实现前的唯一决策来源；实现、测试、文档与本文不一致视为未完成。

## 1. 目标与非目标

### 1.1 目标

1. 新增 `mall-payment-service`（端口 `8086`），独占 `t_payment_order`、`t_payment_info`、`t_payment_app`、`t_payment_channel`、`t_payment_deal` 的写入。
2. 支付回调（微信/支付宝）、支付 app/channel/config、支付查询与关闭渠道等 Controller 迁入 payment-service，由网关直连。
3. `order` / `refund` / `bill` / 两个 BFF 对 payment 的依赖全部收敛到 `cc.ivera.api.payment.*` 契约，mall-core 只保留远程适配器。
4. payment 对 order 的读取/建单/回写 codeUrl/关单 CAS 改为 `mall-api-order` 契约的远程调用，payment 不再引用 `OrderInfoService`、`OrderRepository`。
5. 事务性发件箱、消费去重、分布式锁等跨服务基础设施抽出为 `mall-infra`，payment-service 与 mall-core 共用，不落到 `mall-common`（避免 user/product 服务被强塞 AMQP/Redisson）。
6. 网关新增 payment 直连路由；退款查询与退款通知仍留在 BFF，避免 payment 反向依赖 refund。
7. 全量回归保持绿，文档同步。

### 1.2 非目标

- 不拆库、不拆 schema、不改端口 `8080/8081/8082/8083/8084`。
- 不抽取 refund / order / bill。
- 不改退款额度权威（`RefundPolicy` / order 冻结接口）与 `t_refund_*` 结构。
- 不引入 Seata / XA。
- 不改变 `t_payment_deal` 的成交唯一性语义，不改 MQ 消息体字段。
- 不把支付渠道密钥写入代码或配置文件；仍从 `t_payment_app` 读取。

## 2. 目标拓扑

```text
gateway :8080
  ├─ /api/admin/**、/api/reconciliation/** ─────────→ admin-bff :8082
  ├─ /api/wx-pay/refunds/notify
  │  /api/wx-pay/query-refund/**
  │  /api/ali-pay/trade/fastpay/refund/** ──────────→ user-bff :8081（退款域）
  ├─ /api/payment-config/**
  │  /api/payment-app/**
  │  /api/payment-channel/**
  │  /api/wx-pay-v2/**
  │  /api/wx-pay/**
  │  /api/ali-pay/** ───────────────────────────────→ payment-service :8086
  └─ 其余 /api/** ─────────────────────────────────→ user-bff :8081

payment-service :8086
  ├─ 公有 /api/**（支付回调与支付配置，AuthInterceptor 规则不变）
  ├─ 内部 /internal/payment/**（INTERNAL_SERVICE_TOKEN）
  └─ 出站：order :8081 /internal/order/**、RabbitMQ

mall-core（运行在 user-bff / admin-bff）
  └─ payment 仅保留 cc.ivera.payment.infrastructure.remote.* 远程适配器
```

路由匹配顺序：先退款专用路由，再 payment 路由，最后 user-bff 兜底。Spring Cloud Gateway 按声明顺序首个匹配生效。

## 3. 模块与依赖

### 3.1 新增模块

| 模块 | 内容 | 主要依赖 |
|---|---|---|
| `mall-api-order` | 支付需要的 order 契约与模型（包名保持不变） | `mall-common` |
| `mall-api-payment` | payment 对外契约、快照模型、渠道退款 DTO、支付事件拓扑、微信通知验签支持 | `mall-common`、web、redis、amqp、wechatpay SDK |
| `mall-infra` | 事务性发件箱、消费去重、分布式锁、JSON/HTTP/金额工具 | `mall-common`、amqp、redisson、mybatis-plus |
| `mall-payment-service` | payment 应用实现、持久化、渠道适配、Controller、internal API | `mall-api-payment`、`mall-api-order`、`mall-infra`、`mall-common` |

### 3.2 依赖方向

```text
mall-common
  ├─ mall-api-order
  ├─ mall-api-payment
  └─ mall-infra
        ├─ mall-api-order
        ├─ mall-api-payment
        └─ mall-payment-service

mall-core → mall-api-order + mall-api-payment + mall-infra + mall-api-user + mall-api-product
user-bff / admin-bff → mall-core
user-service → mall-api-user
product-service → mall-api-product
```

禁止：`mall-payment-service → mall-core`；`mall-api-payment → mall-core`；`mall-core → mall-payment-service`。

### 3.3 父 pom

`backend/pom.xml` 的 `<modules>` 在 `mall-common` 之后加入 `mall-api-order`、`mall-api-payment`、`mall-infra`，在 `mall-product-service` 之后加入 `mall-payment-service`；`dependencyManagement` 补四个模块。

## 4. 文件搬迁清单

### 4.1 mall-core → mall-api-order（包名不变）

- `cc.ivera.order.domain.model.OrderInfo`
- `cc.ivera.order.domain.enums.OrderStatus`、`FulfillmentStatus`、`OrderLifecycleStatus`、`OrderRefundStatus`
- `cc.ivera.payment.domain.enums.PayStatus`（`pay_status` 由 order 拥有，放 api-order）
- `cc.ivera.api.order.OrderStatusCommandApi`
- 新增 `cc.ivera.api.order.OrderPaymentApi`：

```java
public interface OrderPaymentApi {
    OrderInfo getOrderByOrderNo(String orderNo);
    OrderInfo createOrReuseOrder(Long productId, String paymentType, Long paymentAppId, String paymentChannelCode);
    void saveCodeUrl(String orderNo, String codeUrl);
    String getOrderStatus(String orderNo);
}
```

`cc.ivera.api.order.OrderQueryApi`、`OrderRefundQuotaApi` 留在 mall-core（仅 mall-core 内部使用）。

### 4.2 mall-core → mall-api-payment（包名不变）

- `cc.ivera.api.payment.PaymentOrderQueryApi` / `PaymentOrderCommandApi` / `PaymentChannelRefundApi`
- `cc.ivera.payment.domain.model.PaymentOrder`、`PaymentApp`、`PaymentChannel`、`PaymentAppConfig`
- `cc.ivera.payment.domain.enums.PaymentOrderStatus`、`PayType`、`ChannelRefundState`
- `cc.ivera.payment.domain.gateway.PaymentConfigGateway`
- `cc.ivera.payment.application.PaymentSuccessService`、`ChannelPaymentQueryDispatcher`、`ChannelOrderStatusDispatcher`
- `cc.ivera.payment.application.dto.ChannelRefundCommand/Result/Query/Status/SyncResult`、`ChannelOrderQueryVO`、`cc.ivera.payment.application.vo.StringResultVO`（以编译错误为准补齐外部引用类型）
- `cc.ivera.payment.infrastructure.mq.PaymentEventRabbitConfig`
- `cc.ivera.payment.interfaces.support.WxPayNotifyHandler`、`WechatPay2ValidatorForRequest`、`WxPayPrivateKeyUtil`（退款通知仍在 BFF 使用，支付通知在 payment-service 使用，两边共用同一份）

`PaymentDeal`、`PaymentInfo`、payment 仓储端口/PO/Mapper/Converter、`PaymentConfigLoader`、`AliPayService`、`WxPayOrderFacade`、`WxPayRefundFacade`、各 `*ServiceImpl` 不进 api 模块，全部留在 payment-service。

### 4.3 mall-core → mall-infra（包名不变）

- `cc.ivera.shared.domain.mq.*`（`LocalMessageService`、`LocalMessageBizType`、`ConsumerDedupeService`、`OrderCloseMessage`、`RefundStatusSyncMessage`、三个支付事件消息）
- `cc.ivera.shared.infrastructure.mq.*`（`LocalMessage`、`LocalMessageMapper`、`LocalMessageServiceImpl`、`LocalMessageSendJob`、`RabbitReliabilityConfig`、`ConsumerDedupePO/Mapper/ServiceImpl`）
- `cc.ivera.shared.domain.lock.*`、`cc.ivera.shared.infrastructure.lock.*`
- `cc.ivera.shared.infrastructure.util.JsonUtils`、`HttpUtils`、`MoneyUtils`、`HttpClientUtils`（仅迁被 payment-service 与 mall-core 同时引用的；只被一方引用的留在原处）
- `resources/mapper/LocalMessageMapper.xml`（如存在）

### 4.4 mall-core → mall-infra → mall-common

`JsonUtils`、`HttpUtils`、`MoneyUtils` 为纯工具且无框架自动装配，若 api 模块也需要则放 `mall-common`；`HttpClientUtils` 若引入 Apache HttpClient，统一放 `mall-infra`。

### 4.5 mall-user-bff 的 payment Controller

迁入 `mall-payment-service/src/main/java/cc/ivera/payment/interfaces/`：

- `PaymentConfigController`（`/api/payment-config`）
- `PaymentAppController`（`/api/payment-app`）
- `PaymentChannelController`（`/api/payment-channel`）
- `WxPayV2Controller`（`/api/wx-pay-v2`）
- `WxPayController`（`/api/wx-pay`，剔除 `refunds/notify` 与 `query-refund`）
- `AliPayController`（`/api/ali-pay`，剔除 `trade/fastpay/refund/{refundNo}`）
- `WxPayNotifyHandler`、`WechatPay2ValidatorForRequest` 的实际落点在 `mall-api-payment`，payment-service 通过依赖获得

留在 user-bff（新建两个薄 Controller）：

- `cc.ivera.refund.interfaces.WxPayRefundNotifyController`：`POST /api/wx-pay/refunds/notify`，用 `WxPayNotifyHandler` 验签后调 `PaymentChannelRefundApi.processRefundNotify`（远程），再 `RefundApplicationService.applyRefundSync`。
- `cc.ivera.refund.interfaces.PaymentRefundQueryController`：`GET /api/wx-pay/query-refund/{refundNo}`、`GET /api/ali-pay/trade/fastpay/refund/{refundNo}`，先读本地退款单，再调 `PaymentChannelRefundApi` 查询渠道。

### 4.6 mall-payment-service 目录

保留原有 `cc.ivera.payment` 四层结构：

```text
application / domain / infrastructure / interfaces
```

新增：

- `cc.ivera.paymentservice.PaymentServiceApplication`（`scanBasePackages = "cc.ivera"`、`@EnableScheduling`，不开启 `@EnableRabbit`）
- `cc.ivera.payment.interfaces.PaymentInternalController`（`/internal/payment/**`）
- `cc.ivera.payment.infrastructure.remote.OrderServiceRemoteAdapter`（实现 `OrderPaymentApi`、`OrderStatusCommandApi`）
- `cc.ivera.payment.interfaces.config.InternalServiceAuthInterceptor` / `InternalServiceWebConfig`（照搬 user-service）
- `cc.ivera.payment.security.UserAuthRemoteVerifier`（实现 `AccessTokenVerifier`，调 user-service `/internal/user/auth/verify`）

## 5. 契约与内部接口

### 5.1 payment-service 暴露给 mall-core（`/internal/payment/**`）

由 `PaymentInternalController` 实现，方法一一对应下列 bean，返回 `R<T>`：

| 契约 | 本地 bean | 端点前缀 |
|---|---|---|
| `PaymentOrderQueryApi` | `PaymentOrderRepository` / `PaymentOrderService` | `/internal/payment/orders` |
| `PaymentOrderCommandApi` | `PaymentOrderService` | `/internal/payment/orders` |
| `PaymentChannelRefundApi` | `PaymentChannelRefundInternalApiAdapter` | `/internal/payment/channel-refunds` |
| `PaymentConfigGateway` | `PaymentConfigLoader` | `/internal/payment/config` |
| `PaymentSuccessService` | `PaymentSuccessServiceImpl` | `/internal/payment/success` |
| `ChannelPaymentQueryDispatcher` | 同名实现 | `/internal/payment/channel-query` |
| `ChannelOrderStatusDispatcher` | 同名实现 | `/internal/payment/channel-status` |

集合类参数用 JSON body，单值用路径参数；金额单位仍是分。

### 5.2 mall-core 提供的远程适配器

新增在 `cc.ivera.payment.infrastructure.remote`：

- `PaymentOrderRemoteAdapter implements PaymentOrderQueryApi, PaymentOrderCommandApi`
- `PaymentChannelRefundRemoteAdapter implements PaymentChannelRefundApi`
- `PaymentConfigRemoteAdapter implements PaymentConfigGateway`
- `PaymentSuccessRemoteAdapter implements PaymentSuccessService`
- `ChannelPaymentQueryRemoteAdapter implements ChannelPaymentQueryDispatcher`
- `ChannelOrderStatusRemoteAdapter implements ChannelOrderStatusDispatcher`

同时删除 `cc.ivera.payment.infrastructure.gateway.PaymentInternalApiAdapter` 与 `PaymentChannelRefundInternalApiAdapter`（本地实现已被远程适配器取代）。

配置：`payment.service.base-url`（默认 `http://127.0.0.1:8086`）、`internal.service.token`。HTTP 客户端沿用 `RestClient + R<T>` 现有风格。

### 5.3 mall-core 暴露给 payment-service（`/internal/order/**`）

新增 `cc.ivera.order.interfaces.OrderInternalController`，注入 `OrderInfoService`：

- `GET /internal/order/payment/{orderNo}` → `OrderInfo`
- `POST /internal/order/payment/create-or-reuse` → `OrderInfo`
- `POST /internal/order/payment/{orderNo}/code-url` → `void`
- `GET /internal/order/payment/{orderNo}/status` → `String`
- `POST /internal/order/status/close-if-not-pay` → `boolean`

`OrderInfoServiceImpl implements OrderPaymentApi` 直接实现前四个方法；`close-if-not-pay` 复用 `OrderStatusCommandApi` 的实现。不新增业务逻辑。

### 5.4 payment-service 的 order 远程适配器

`OrderServiceRemoteAdapter implements OrderPaymentApi, OrderStatusCommandApi`，基址 `order.service.base-url`（默认 `http://127.0.0.1:8081`，order 仍运行在 user-bff 进程）。

## 6. 网关路由

`mall-gateway/src/main/resources/application.yml` 在 user-bff 兜底路由之前按顺序加入：

```yaml
# 1) 退款域专用（必须在 payment 路由之前）
- id: mall-user-bff-refund-channel
  uri: ${MALL_USER_BFF_URI:http://127.0.0.1:8081}
  predicates:
    - Path=/api/wx-pay/refunds/notify,/api/wx-pay/query-refund/**,/api/ali-pay/trade/fastpay/refund/**

# 2) payment 直连
- id: mall-payment-service
  uri: ${MALL_PAYMENT_SERVICE_URI:http://127.0.0.1:8086}
  predicates:
    - Path=/api/payment-config/**,/api/payment-app/**,/api/payment-channel/**,/api/wx-pay-v2/**,/api/wx-pay/**,/api/ali-pay/**
```

CORS 配置沿用现有全局设置，不新增 per-route CORS。

## 7. payment-service 配置（`application.yml`）

必须包含：

- `server.port: 8086`
- 数据源（DM8）、`mybatis-plus`、Redis、RabbitMQ（与 user-bff 同库同实例）
- `internal.service.token`、`internal.service.base-path: /internal`
- `order.service.base-url: ${MALL_USER_BFF_URI:http://127.0.0.1:8081}`
- `local-message.relay-enabled: false`（发件箱扫描仍只由 user-bff 执行）
- 从 `application-core.yml` 复制 `payment.*` 中与支付渠道、支付 app、微信/支付宝 SDK 相关的键；不复制 `refund.*` 扫描周期
- 关闭 `spring.rabbitmq.listener.simple.auto-startup`（payment 不消费）

`application-core.yml` 增加 `payment.service.base-url: ${MALL_PAYMENT_SERVICE_URI:http://127.0.0.1:8086}`。

## 8. 发件箱与 MQ

- `LocalMessageSendJob` 增加 `@ConditionalOnProperty(prefix = "local-message", name = "relay-enabled", havingValue = "true", matchIfMissing = true)`；payment-service 配 `false`，避免与 user-bff 重复扫描同一张 `t_local_message`。
- payment-service 仍通过 `saveAndPublishAfterCommit` 在本地事务提交后立即投递；user-bff 的扫描任务是重试兜底。
- `PaymentEventRabbitConfig` 随 api-payment 同时被 user-bff 与 payment-service 加载，两边都声明同一套 exchange/queue，声明幂等。
- 不改 `t_local_message`、`t_consumer_dedupe`、`t_payment_deal` 结构；本阶段无 schema 变更。
- 消费侧（order/refund）代码不迁移，只换包所在模块。

## 9. 测试

### 9.1 迁移

- `PaymentSuccessServiceImplTest`、`PaymentDealConverterTest`、`PaymentOrderAggregateTest` → `mall-payment-service/src/test/java`（包名不变）。
- `PaymentEventRabbitConfigTest` → `mall-api-payment/src/test/java`。
- `UserServiceRemoteAdapterTest` 等 user/product 测试留在 mall-core。
- mall-core 中引用 payment 测试替身的用例（`BillReconcileServiceImplTest`、`RefundOrderServiceImplTest`、`RefundApplicationServiceImplTest`、`ExceptionRefundServiceImplTest`、`CheckoutServiceImplTest`、`OrderAggregateTest`、`OrderCloseConsumerTest`、`TimeoutOrderCloseSchedulerTest`）保持编译通过，必要时只调整 import（类型仍在同一包名）。
- `ContextBoundaryTest`：删除已不存在的 payment 实现规则；新增 `mall-payment-service` 的边界测试，断言 `cc.ivera.payment.domain` 不依赖 Spring/MyBatis、`cc.ivera.payment` 不依赖 `cc.ivera.order.infrastructure`/`cc.ivera.refund`.

### 9.2 新增

- `PaymentInternalControllerTest`：覆盖订单查询、关单、渠道退款、配置读取、成交受理的 R 包装与参数校验。
- `OrderServiceRemoteAdapterTest`：覆盖创建/读取/保存 codeUrl/关单的请求路径与异常透传。
- `PaymentServiceApplicationTest` 不启动真实中间件；如需上下文测试，使用 `@SpringBootTest(webEnvironment = NONE)` 会连接 DB，**不采用**，改为纯对象测试。

### 9.3 回归命令

```powershell
$env:JAVA_HOME='D:\develop\java\jdk25.0.5_0'; $env:Path="$env:JAVA_HOME\bin;$env:Path;"
cd backend
mvn test
cd ..\user-ui
npm run test:logic
cd ..\admin-ui
npm run build
cd ..\user-ui
npm run build
git diff --check
```

## 10. 文档同步

- `README.md`：模块/端口表、启动顺序（payment-service 在 user-bff 之后或同时）、`MALL_PAYMENT_SERVICE_URI`、回归命令、表数量（仍 25 张）。
- `CODE_INTRO.md`：服务拓扑、payment 写入边界、`/internal/payment/**` 与 `/internal/order/**` 契约、发件箱单扫描方、网关路由顺序、P4b 边界。
- `backend/docs/RABBITMQ_OPERATIONS.md`：payment 事件由 payment-service 发布、user-bff 扫描兜底、两边声明同一拓扑、回滚步骤。
- `AGENTS.md`：模块清单、端口 8086、payment 只由 payment-service 写入、后台任务/扫描仍只在 user-bff、测试基线按实测更新。
- `spec/superpowers/plan/microservice-split/plan.md`：P4 标记全部完成，下一阶段 P5 refund。

## 11. 验收标准

1. `mvn test` 全绿（测试类/用例数按实测更新文档）。
2. `user-ui` 逻辑测试与两个前端构建通过。
3. `mall-core` 中不存在 `cc.ivera.payment` 的非 api/remote 实现；不存在 `cc.ivera.payment.infrastructure.persistence`。
4. `mall-payment-service` 中不存在 `cc.ivera.order.application`/`cc.ivera.order.domain.repository`/`cc.ivera.refund` 引用；order 访问只经 `OrderPaymentApi`/`OrderStatusCommandApi`。
5. 网关按顺序命中：退款通知/查询走 user-bff，其余 `/api/wx-pay/**`、`/api/ali-pay/**`、`/api/wx-pay-v2/**`、`/api/payment-*` 走 payment-service。
6. 支付成功仍只产生一笔 `t_payment_deal`；重复/晚到事件链路不变。
7. 退款通知仍完成“验签 → 渠道处理 → 退款状态回写”，payment-service 不写 `t_refund_*`。
8. `local-message.relay-enabled=false` 在 payment-service 生效，`t_local_message` 只由 user-bff 扫描重试。

## 12. 回滚

- 本阶段无数据库变更，回滚不涉及数据修复。
- 回滚步骤：部署上一版本 backend（payment 实现回到 mall-core/BFF）→ 停止 payment-service → 删除网关 payment 直连路由 → 恢复 user-bff 兜底路由。
- 若已切流，先把网关 payment 路由摘除，确认前端支付/回调恢复后再停止进程。
