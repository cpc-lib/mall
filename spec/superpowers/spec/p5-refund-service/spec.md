# P5 refund 物理抽取规格（mall-refund-service）

> 关联计划：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 4.3 / P5 节。
> 前置：P4b（payment 物理抽取）已完成。本规格只做 P5：把 `refund` 上下文从单体进程搬到独立服务，并把跨上下文依赖改为远程契约。
> 本文档是实现前的唯一决策来源；实现、测试、文档与本文不一致视为未完成。

## 1. 目标与非目标

### 1.1 目标

1. 新增 `mall-api-refund`（退款对外契约与退款账模型）与 `mall-refund-service`（端口 `8087`），由后者独占 `t_refund_info`、`t_refund_item`、`t_refund_order` 的写入。
2. 全部退款 Controller 迁入 refund-service，由网关直连；`/api/order/{orderNo}/cancel` 同步迁入，避免 BFF 持有退款写路径。
3. refund 对 order / payment / product 的依赖全部收敛为 `mall-api-order`、`mall-api-payment`、`mall-api-product` 契约的远程调用，refund-service 不依赖 `mall-core`。
4. `bill` 通过 `RefundLedgerQueryApi` 远程读取退款账；mall-core 只保留远程适配器。
5. 退款 MQ 消费者（重复/晚到支付冲正、退款状态同步）与 `RefundStatusSyncScheduler` 迁入 refund-service；user-bff 只保留 Outbox 中继。
6. 网关新增 refund 直连路由，顺序必须早于 payment 与 admin 路由。
7. 全量回归保持绿，文档与测试基线同步。

### 1.2 非目标

- 不拆库、不拆 schema；refund-service 与其他进程仍同库同 schema。
- 不抽取 order / bill；order 仍运行在 mall-core（user-bff / admin-bff 进程）。
- **不改** order 侧退款额度模型为计划 4.3 的 `refund-freeze/refund-release + requestHash` 复合接口（见 §12 偏差说明）。
- 不新增 `t_refund_*` 列与唯一键（见 §12）。
- 不改退款状态机、金额尾差规则、库存处置规则、MQ 消息体与队列名。
- 不改变 `t_refund_order` 的现有字段语义。
- 不引入 Seata / XA。

## 2. 目标拓扑与网关路由

```text
gateway :8080（按声明顺序首个匹配生效）
  1) /api/refund-applies/**
     /api/refund-info/**
     /api/wx-pay/refunds
     /api/wx-pay/refunds/**
     /api/wx-pay/query-refund/**
     /api/ali-pay/trade/refund
     /api/ali-pay/trade/refund/**
     /api/ali-pay/trade/fastpay/refund/**
     /api/admin/refund/**
     /api/order/*/cancel ─────────────────────────────→ refund-service :8087
  2) /api/admin/**、/api/reconciliation/** ───────────→ admin-bff :8082
  3) /api/payment-config/**、/api/payment-app/**
     /api/payment-channel/**、/api/wx-pay-v2/**
     /api/wx-pay/**、/api/ali-pay/** ─────────────────→ payment-service :8086
  4) 其余 /api/** ───────────────────────────────────→ user-bff :8081

refund-service :8087
  ├─ 公有 /api/**（共享 AuthInterceptor，管理员校验按既有路径规则）
  ├─ 内部 /internal/refund/**（X-Internal-Service-Token）
  └─ 出站：order :8081、payment :8086、product :8084、RabbitMQ

mall-core（运行在 user-bff / admin-bff）
  └─ 退款仅保留 cc.ivera.refund.infrastructure.remote.RefundLedgerRemoteAdapter
```

路由注意事项：

- `/api/wx-pay/refunds` 与 `/api/wx-pay/refunds/**` 必须排在 `/api/wx-pay/**` 之前，否则退款申请与退款通知会被 payment-service 截获。
- `/api/admin/refund/**` 必须排在 `/api/admin/**` 之前。
- `/api/order/*/cancel` 使用单段通配，只命中取消订单入口，不劫持其它 `/api/order/**`。

## 3. 模块与依赖

### 3.1 新增模块

| 模块 | 内容 | 主要依赖 |
|---|---|---|
| `mall-api-refund` | `RefundLedgerQueryApi`、退款账模型 `RefundOrder`、退款状态同步 MQ 拓扑 `RefundStatusSyncRabbitConfig` | `mall-common`、spring-amqp、lombok |
| `mall-refund-service` | refund 四层实现、退款 Controller、内部契约、远程适配器 | `mall-api-refund`、`mall-api-order`、`mall-api-payment`、`mall-api-product`、`mall-infra`、`mall-common` |

### 3.2 依赖方向

```text
mall-common
  ├─ mall-api-order
  ├─ mall-api-payment
  ├─ mall-api-product
  ├─ mall-api-refund
  └─ mall-infra
        └─ mall-refund-service → mall-api-refund / mall-api-order / mall-api-payment / mall-api-product / mall-infra

mall-core → mall-api-order + mall-api-payment + mall-api-product + mall-api-user + mall-api-refund + mall-infra
user-bff / admin-bff → mall-core
```

禁止：`mall-refund-service → mall-core`；`mall-api-refund → mall-core`；`mall-core → mall-refund-service`。

### 3.3 父 pom

`backend/pom.xml` 的 `<modules>` 在 `mall-api-payment` 之后加入 `mall-api-refund`，在 `mall-payment-service` 之后加入 `mall-refund-service`；`dependencyManagement` 补两个模块。

## 4. 文件搬迁清单

### 4.1 mall-core → mall-api-refund（包名不变）

- `cc.ivera.api.refund.RefundLedgerQueryApi`
- `cc.ivera.refund.domain.model.RefundOrder`
- `cc.ivera.refund.infrastructure.config.RefundStatusSyncRabbitConfig`（user-bff 与 refund-service 都需声明同一套退款拓扑，因此放契约模块，做法与 P4b 的 `PaymentEventRabbitConfig` 一致）
- 若 `RefundOrder` 字段直接引用其它枚举/类型，按编译错误最小搬迁同包类型（不得搬迁仓储、PO、Mapper、ServiceImpl）。

### 4.2 mall-core → mall-refund-service

全部 `cc.ivera.refund.**` 其余实现，包括：

- `application`：`RefundApplicationService`、`RefundInfoService`、`RefundOrderService`、`ExceptionRefundService`、`RefundStatusSyncMessageService`、`RefundStatusSyncResult`、`OrderRefundStatusService`、`application.impl.*`、`application.dto.*`、`application.vo.*`、`application.event.*`
- `domain`：`model`（除 `RefundOrder`）、`enums`、`policy.RefundPolicy`、`repository.*`
- `infrastructure`：`persistence.po/mapper/converter/repository`、`config`（除 `RefundStatusSyncRabbitConfig`）
- `interfaces`：`mq.ExceptionPaymentRefundConsumer`、`mq.RefundStatusSyncConsumer`、`job.RefundStatusSyncScheduler`
- 资源：`mall-core/src/main/resources/mapper/RefundInfoMapper.xml`、`RefundItemMapper.xml`、`RefundOrderMapper.xml`

### 4.3 删除

- `cc.ivera.refund.infrastructure.gateway.RefundInternalApiAdapter`（由远程适配器取代）
- mall-user-bff：`cc.ivera.refund.interfaces.RefundApplyController`、`RefundApplicationController`、`RefundInfoController`、`WxPayRefundNotifyController`、`PaymentRefundQueryController`
- mall-admin-bff：`cc.ivera.refund.interfaces.AdminRefundOrderController`
- mall-user-bff `OrderShipmentController` 中 `cancelPaidOrder` 方法与 `RefundOrderService` 注入

### 4.4 Controller 新归属（refund-service `cc.ivera.refund.interfaces`）

| Controller | 路径 | 来源 |
|---|---|---|
| `RefundApplyController` | `/api/refund-applies` | user-bff |
| `RefundApplicationController` | `/api/refund-info/apply`、`/api/wx-pay/refunds`、`/api/ali-pay/trade/refund` | user-bff |
| `RefundInfoController` | `/api/refund-info` | user-bff |
| `WxPayRefundNotifyController` | `/api/wx-pay/refunds/notify` | user-bff |
| `PaymentRefundQueryController` | `/api/wx-pay/query-refund/**`、`/api/ali-pay/trade/fastpay/refund/**` | user-bff |
| `AdminRefundOrderController` | `/api/admin/refund` | admin-bff |
| 新增 `RefundOrderCancelController` | `POST /api/order/{orderNo}/cancel` | 取自 `OrderShipmentController` |

`OrderShipmentController` 保留物流查询与确认收货，不再依赖退款上下文。

### 4.5 refund-service 目录

保留 `application / domain / infrastructure / interfaces` 四层，新增：

- `cc.ivera.refundservice.RefundServiceApplication`（`scanBasePackages = "cc.ivera"`、`@EnableScheduling`、`@EnableRabbit`）
- `cc.ivera.refund.interfaces.RefundInternalController`（`/internal/refund/**`）
- `cc.ivera.refund.infrastructure.remote.*`（§5.2）
- `cc.ivera.refund.interfaces.config.InternalServiceAuthInterceptor` / `InternalServiceWebConfig`（照搬 payment-service）
- `cc.ivera.refund.security.UserAuthRemoteVerifier`（实现 `AccessTokenVerifier`，调 user-service `/internal/user/auth/verify`）
- `resources/application.yml`

## 5. 契约与内部接口

### 5.1 refund-service 暴露给 mall-core（`/internal/refund/**`）

由 `RefundInternalController` 实现，返回 `R<T>`：

| 端点 | 请求 | 响应 | 对应契约 |
|---|---|---|---|
| `GET /internal/refund/ledger` | `refundNos`（逗号分隔或重复参数） | `List<RefundOrder>` | `RefundLedgerQueryApi.listByRefundNos` |
| `GET /internal/refund/ledger/success` | `start`、`end`（时间戳毫秒，左闭右开） | `List<RefundOrder>` | `RefundLedgerQueryApi.listSuccessBySuccessTimeRange` |

### 5.2 refund-service 的远程适配器

新增在 `cc.ivera.refund.infrastructure.remote`：

- `OrderRefundRemoteAdapter implements OrderQueryApi, OrderRefundQuotaApi, OrderStatusCommandApi, OrderRefundStatusCommandApi`
- `PaymentChannelRefundRemoteAdapter implements PaymentChannelRefundApi`
- `PaymentOrderRemoteAdapter implements PaymentOrderQueryApi, PaymentOrderCommandApi`
- `RefundInventoryRemoteAdapter`（实现退款域端口，见 5.4）

配置：`order.service.base-url`（默认 `http://127.0.0.1:8081`）、`payment.service.base-url`（默认 `http://127.0.0.1:8086`）、`product.service.base-url`（默认 `http://127.0.0.1:8084`）、`internal.service.token`。HTTP 客户端沿用 mall-core 现有 `RestClient + R<T>` 风格，并带 `X-Internal-Service-Token`。

`PaymentConfigGateway` 不注入：退款代码只使用静态常量 `CHANNEL_OFFLINE`，直接保留常量比较。

### 5.3 mall-core 暴露给 refund-service（`/internal/order/**`）

在现有 `OrderInternalController` 上扩展，由 `OrderInternalApiAdapter`（已实现 `OrderQueryApi`、`OrderRefundQuotaApi`、`OrderStatusCommandApi`）委托：

| 端点 | 请求体/参数 | 响应 |
|---|---|---|
| `GET /internal/order/refund/{orderNo}` | - | `OrderInfo` |
| `GET /internal/order/refund/{orderNo}/items` | - | `List<OrderItem>` |
| `GET /internal/order/refund/items/{itemId}` | - | `OrderItem` |
| `POST /internal/order/refund/quota/{orderNo}/freeze` | `{amount}` | `int` |
| `POST /internal/order/refund/quota/{orderNo}/release` | `{amount}` | `int` |
| `POST /internal/order/refund/quota/{orderNo}/settle` | `{amount}` | `int` |
| `POST /internal/order/refund/quota/{orderNo}/apply-status` | - | `int` |
| `POST /internal/order/refund/quota/{orderNo}/close-if-full-refunded` | - | `int` |
| `POST /internal/order/refund/quota/item/{itemId}/freeze` | `{qty, amount}` | `int` |
| `POST /internal/order/refund/quota/item/{itemId}/release` | `{qty, amount}` | `int` |
| `POST /internal/order/refund/quota/item/{itemId}/settle` | `{qty, amount}` | `int` |
| `POST /internal/order/refund/quota/item/{itemId}/add-restocked` | `{qty}` | `int` |
| `POST /internal/order/refund/status/{orderNo}` | `{status}` | `void` |
| `POST /internal/order/status/close-oversold` | `{orderNo}` | `void` |

新增 `cc.ivera.api.order.OrderRefundStatusCommandApi`（放 `mall-api-order`）：

```java
public interface OrderRefundStatusCommandApi {
    void updateLegacyStatus(String orderNo, OrderStatus status);
}
```

由 `OrderInternalApiAdapter` 实现，内部调用 `OrderInfoService.updateStatusByOrderNo`。

同时把 `cc.ivera.api.order.OrderQueryApi`、`OrderRefundQuotaApi` 从 mall-core 迁到 `mall-api-order`（包名不变），供 refund-service 依赖。

### 5.4 退款库存端口

为避免让 refund-service 实现 `InventoryService` 全量方法，新增退款域端口（放 refund-service `domain.gateway`）：

```java
public interface RefundInventoryGateway {
    void restockForRefund(String refundNo, List<RefundStockLine> items, boolean afterReceipt);
    void writeOffLostForRefund(String refundNo, List<RefundStockLine> items, boolean afterReceipt);
}
```

`RefundInventoryRemoteAdapter` 调用 product-service 既有 `POST /internal/product/inventory/refund-restock`、`/inventory/refund-lost`，请求体复用 `cc.ivera.product.application.dto.InventoryRefundRequest` 与 `RefundStockLine`（均在 `mall-api-product`）。

`RefundOrderServiceImpl` 的 `InventoryService` 注入替换为 `RefundInventoryGateway`。

## 6. 运行时归属

| 能力 | 迁移前 | 迁移后 |
|---|---|---|
| `ExceptionPaymentRefundConsumer` | user-bff（mall-core） | refund-service |
| `RefundStatusSyncConsumer` | user-bff（mall-core） | refund-service |
| `RefundStatusSyncScheduler` | user-bff（mall-core） | refund-service |
| `RefundStatusSyncRabbitConfig` | mall-core | mall-api-refund（user-bff 与 refund-service 均声明） |
| Outbox 中继 `LocalMessageSendJob` | user-bff | user-bff（不变） |
| 退款状态同步消息生产 | refund 代码内 | refund-service（写 `t_local_message`，由 user-bff 中继发布） |

约束：

- refund-service `spring.rabbitmq.listener.simple.auto-startup` 保持默认 `true`，ACK 模式仍为 `manual`、`default-requeue-rejected=false`。
- refund-service `local-message.relay-enabled: false`，避免与 user-bff 双发布；这是同库阶段的有意取舍，待各服务独立库后再切换为各自中继。
- user-bff 不再注册退款消费者与退款扫描任务；退款代码删除后相关 Bean 自然消失。
- `payment.duplicate.refund.queue`、`payment.late.refund.queue` 由 `PaymentEventRabbitConfig`（mall-api-payment）声明，refund-service 依赖 mall-api-payment 后自动获得声明，无需重复定义队列参数。

## 7. 配置

### 7.1 `mall-refund-service/src/main/resources/application.yml`

以 `mall-payment-service` 的 `application.yml` 为模板，差异：

- `server.port: ${SERVER_PORT:8087}`、`spring.application.name: mall-refund-service`
- `spring.rabbitmq.listener.simple.auto-startup` 不关闭（消费退款队列）
- `order.service.base-url: ${ORDER_SERVICE_BASE_URL:http://127.0.0.1:8081}`
- `payment.service.base-url: ${PAYMENT_SERVICE_BASE_URL:http://127.0.0.1:8086}`
- `product.service.base-url: ${PRODUCT_SERVICE_BASE_URL:http://127.0.0.1:8084}`
- `internal.service.token: ${INTERNAL_SERVICE_TOKEN:}`
- `local-message.relay-enabled: false`
- 保留 `payment.refund.status-sync-delay-ms`、`payment.refund.status-sync-scan-ms`
- `mybatis-plus.mapper-locations: classpath:mapper/*.xml`

### 7.2 mall-core

- `application-core.yml` 增加 `refund.service.base-url: ${REFUND_SERVICE_BASE_URL:http://127.0.0.1:8087}` 与超时配置。
- `mall-core/pom.xml` 增加 `mall-api-refund` 依赖；删除随退款实现迁出的无用依赖（以编译结果为准）。

### 7.3 网关

`mall-gateway/src/main/resources/application.yml` 增加 §2 的 refund 路由，位置在现有 admin-bff 路由之前。

## 8. 数据与不变量

- refund-service 独占写 `t_refund_info`、`t_refund_item`、`t_refund_order`，其它服务只读（bill 通过内部契约）。
- 继续遵守：
  - 退款金额与分项数量冻结走 order CAS，refund 不直接写订单表。
  - `order_item.restocked_qty` 的累加守卫在退款侧先 `addRestockedQty` CAS，再调商品回补。
  - 渠道退款唯一入口 `PaymentChannelRefundApi`，refund 不写 `t_payment_*`。
  - 下游冲正按 `paymentNo` 定位，冲正不改库存。
  - 跨上下文消费使用 `t_consumer_dedupe(consumer, event_id)`，顺序为“业务 → 去重回写 → basicAck”。
- 本次不改 `schema.sql`。

## 9. 测试

### 9.1 迁移测试（mall-core → mall-refund-service）

- `RefundPolicyTest`
- `RefundApplicationServiceImplTest`
- `RefundOrderServiceImplTest`
- `ExceptionRefundServiceImplTest`
- `RefundPOConvertersTest`
- `RefundStatusSyncRabbitConfigTest`
- `RefundStatusSyncConsumerTest`
- `ExceptionPaymentRefundConsumerTest`
- `RefundStatusSyncSchedulerTest`

### 9.2 新增测试

- `RefundInternalControllerTest`：两个账本端点的参数解析与 `R` 包装。
- `RefundLedgerRemoteAdapterTest`（mall-core）：URL、时间参数、`R` 解包、异常转换。
- `OrderRefundRemoteAdapterTest`（refund-service）：读单/读明细/冻结/释放/结算/补库存守卫/状态更新/超卖关单的请求与返回值。
- `PaymentChannelRefundRemoteAdapterTest`（refund-service）：执行退款、查询、通知处理。
- `RefundInventoryRemoteAdapterTest`：回补与货损核销路径。
- `RefundContextBoundaryTest`（ArchUnit）：`cc.ivera.refund` 不得依赖 `cc.ivera.order.application`、`cc.ivera.order.infrastructure`、`cc.ivera.payment.application.impl`、`cc.ivera.product.infrastructure`、`cc.ivera.bill`、`cc.ivera.core`。

### 9.3 回归命令

```powershell
cd backend
mvn test

cd ../user-ui
npm run test:logic
npm run build

cd ../admin-ui
npm run build
```

测试基线在 T8 运行后按实际结果更新 `AGENTS.md` 与 `CODE_INTRO.md`（迁移 9 个测试类，预计总量保持或略增）。

## 10. 文档同步

- `README.md`：模块清单、端口 `8087`、启动顺序、配置项、测试命令。
- `CODE_INTRO.md`：refund 上下文位置、退款内部契约、网关路由、MQ 与定时兜底归属、测试基线。
- `AGENTS.md`：模块与端口、后台任务归属（各领域服务持有自己的消费者/扫描任务，user-bff 只保留 Outbox 中继）、测试基线。
- `backend/docs/RABBITMQ_OPERATIONS.md`：退款队列消费者迁移、Failure/Parking Lot 归属、排障入口。
- `spec/superpowers/plan/microservice-split/plan.md`：P5 实施状态。

## 11. 回滚

- 不涉及 DB 结构变更，回滚只需还原代码与配置：
  1. 删除 `mall-refund-service`、`mall-api-refund`，父 pom 去模块；
  2. 退款实现与 Controller 还原到 mall-core / 两个 BFF；
  3. 网关、`application-core.yml`、BFF 配置还原；
  4. `mvn test` + 前端构建回归。
- 各任务独立可回滚，不跨任务回滚。

## 12. 与拆分计划的偏差（需确认）

| 计划要求 | 本规格处理 | 理由 |
|---|---|---|
| order 侧提供 `refund-freeze/refund-release` 复合接口，按 `refundNo + requestHash` 幂等 | **推迟到 P6 order-service**，本阶段保留现有 order CAS 细粒度接口的远程化 | 复合接口需要 order 侧新增冻结台账（按 `refundNo` 记录金额/明细/requestHash）与新表，属于订单服务重构；与“只做物理抽取”同批实施会把迁移风险与行为变更叠加。现有 order 金额+数量 CAS 已保证并发不超退 |
| 异常冲正按 `(paymentNo, refundType)` 建数据库唯一约束 | **不新增约束**，保留 `findByPaymentNoAndApplyType` + Redis 锁 + payment 侧 `freezeChannelRefund` 的“已付-已退-冻结 >= 本次金额”CAS 三重防线 | `t_refund_order.payment_no` 同时服务于用户部分退款，直接加 `(payment_no, apply_type)` 唯一键会阻止合法的多笔部分退款；需新增专用列/表的方案，宜与 P6 订单一并设计。payment 侧冻结 CAS 已能在并发下阻止二次退款 |
| 同 `refundNo + requestHash` 重试返回原结果、不同 hash 拒绝 | 不实现（当前 API 无幂等键输入，refundNo 由服务端生成） | 重试语义依赖客户端幂等键，属于 P6 的 `Idempotency-Key` 体系；本阶段先保证同号不重复冻结/结算的既有 CAS 行为不变 |

若需要 P5 就完成上表三项，需追加 order 侧冻结台账表与新 API，本规格范围将显著扩大，必须在开工前确认。

## 13. 验收清单

- [x] `mall-api-refund`、`mall-refund-service` 可独立编译，refund-service 不依赖 mall-core。
- [x] 退款写路径只存在于 refund-service；两个 BFF 与 mall-core 无退款 Controller / 实现。
- [x] 网关退款路由早于 payment 与 admin 路由，退款通知与退款查询不再落到 user-bff。
- [x] refund-service 启动后消费 `payment.duplicate.refund.queue`、`payment.late.refund.queue`、`payment.refund.status-sync.release.queue`，并运行退款状态扫描。
- [x] `bill` 通过 `/internal/refund/**` 读取退款账，账账核对行为不变。
- [x] `mvn test` 全量通过；`user-ui` 逻辑测试与构建、`admin-ui` 构建通过。
- [x] `README.md`、`CODE_INTRO.md`、`AGENTS.md`、`RABBITMQ_OPERATIONS.md`、拆分计划已同步。
