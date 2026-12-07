# P6 order-service 拆分规格

> 阶段目标：把订单上下文从 `mall-core` / 两个 BFF 中物理抽取为独立部署的 `mall-order-service`（8085），并补齐计划要求的**下单 Saga 编排**与**请求幂等**。
>
> 依据：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 2、3、4.1、4.2、5、7 节；[AGENTS.md](../../../../AGENTS.md) 第 4–9 节。

## 1. 目标

1. 订单领域实现（`cc.ivera.order.**`）全部迁入 `mall-order-service`，该服务是 `t_order_info`、`t_order_item`、`t_order_shipment` 的唯一写者。
2. 订单相关 Controller 从 `mall-user-bff` / `mall-admin-bff` 迁入 order-service；对外 `/api/**` 契约保持不变（新增一个请求头，见 §8）。
3. 新增 `t_order_request`：下单接口按 `Idempotency-Key` 实现「一次操作最多一个订单，重试返回原结果」。
4. 新增 `t_saga_instance`：下单链路具备持久化 Saga 状态、补偿与崩溃恢复能力。
5. 把订单关单、支付事件消费、超时扫描、物流模拟调度按领域归属迁入 order-service。
6. `mall-core` 不再包含任何 `cc.ivera.order.**` 代码；order-service 不依赖 `mall-core`。

## 2. 非目标

1. **不改库存四桶语义、不改支付成交唯一性、不改退款防超退规则**（AGENTS 5.1–5.6）。
2. **不把「库存预占」前移到落单之前**。原因见 §7.3（需要预分配 `order_item_id`，属于额外契约变更）。
3. 不做物理分库；order-service 与其它服务仍同库同 schema（与 P3/P4/P5 一致）。
4. 不引入 Seata/外部 Saga 引擎；Saga 为服务内轻量实现。
5. 不拆分 `bill`（P7 处理），不改账单核对逻辑。
6. 不重构订单状态机、不改单号规则、不改前端页面结构。

## 3. 现状与差距

| 项 | 现状 | P6 目标 |
|---|---|---|
| 订单实现位置 | `mall-core` 的 `cc.ivera.order.**` | `mall-order-service` |
| 订单 Controller | user-bff：Checkout / OrderInfo / OrderShipment；admin-bff：AdminOrderShipment | 全部在 order-service |
| `/internal/order/**` | `OrderInternalController` 在 mall-core，被 payment/refund 以 8081 调用 | 原路径迁入 order-service，8085；payment/refund 默认地址改 8085 |
| 订单后台任务 | 超时关单、关单消费、支付事件消费、物流模拟都在 user-bff（承载 mall-core） | 迁入 order-service |
| 跨上下文依赖 | checkout 同事务内注入 CartService、ProductRepository/InventoryService、ShippingAddressService、PaymentConfigGateway | 全部改为 `mall-api-*` 契约 + order-service 内远程适配器 |
| 幂等 | 无 | `t_order_request` + `Idempotency-Key` |
| Saga | 无（失败靠本地事务回滚 + afterRollback release） | `t_saga_instance` + 补偿 + 恢复调度 |

## 4. 目标拓扑

```text
user-ui / admin-ui
      │ http://localhost:8080
mall-gateway :8080
      ├─ 退款/订单取消            → mall-refund-service :8087
      ├─ /api/admin/order/**      → mall-order-service  :8085   ← 新增，必须排在 /api/admin/** 之前
      ├─ /api/admin/**、/api/reconciliation/** → mall-admin-bff :8082
      ├─ 支付回调/配置/收银台      → mall-payment-service :8086
      ├─ /api/checkout/**、/api/order-info/**、/api/order/** → mall-order-service :8085 ← 新增
      └─ 其余 /api/**             → mall-user-bff :8081
```

| 服务 | 端口 | P6 后职责 |
|---|---|---|
| gateway | 8080 | 新增 order 路由，仅路由与 CORS |
| user-bff | 8081 | 保留用户/商品/购物车等剩余 Controller 与 Outbox 中继；**不再承载订单** |
| admin-bff | 8082 | 保留管理端其余 Controller；**不再承载订单** |
| order-service | 8085 | 订单实现、订单 Controller、`/internal/order/**`、订单 MQ/定时、Saga、幂等 |
| payment-service | 8086 | 不变；`order.service.base-url` 默认值改 8085 |
| refund-service | 8087 | 不变；`order.service.base-url` 默认值改 8085 |

order-service 包结构仍为 `cc.ivera.order.{interfaces,application,domain,infrastructure}`，遵守 AGENTS 第 4 节依赖方向。

## 5. 文件搬迁清单

### 5.1 `mall-core` → `mall-order-service`（整包迁出）

| 层 | 内容 |
|---|---|
| interfaces | `OrderInternalController`、`TimeoutOrderCloseScheduler`、`MockLogisticsSimulationJob`、`OrderCloseConsumer`、`PaymentSucceededConsumer` |
| application | `CheckoutService(+Impl)`、`OrderInfoService(+Impl)`、`OrderCloseMessageService(+Impl)`、`ShipmentService(+Impl)`、`OrderPaymentResult`、`application.dto.*`、`application.vo.*` |
| domain | `OrderShipment`、`ShipmentStatus`、`OrderRepository`、`OrderShipmentRepository`、`LogisticsGateway`（`OrderInfo/OrderItem/OrderStatus/PayStatus` 等已在 `mall-api-order`，不搬） |
| infrastructure | `persistence.po/mapper/converter/repository.*`、`mq.OrderCloseRabbitConfig`、`logistics.MockLogisticsProvider` |
| resources | `mapper/OrderInfoMapper.xml`、`OrderItemMapper.xml`、`OrderShipmentMapper.xml` |
| test | `CheckoutServiceImplTest`、`OrderAggregateTest`、`OrderPOConvertersTest`、`OrderCloseRabbitConfigTest`、`OrderCloseConsumerTest`、`PaymentSucceededConsumerTest`、`TimeoutOrderCloseSchedulerTest` |

### 5.2 `mall-user-bff` / `mall-admin-bff` → `mall-order-service`

- user-bff：`CheckoutController`、`OrderInfoController`、`OrderShipmentController`
- admin-bff：`AdminOrderShipmentController`

两个 BFF 删除对应 Controller 后，不得残留订单相关 import / Bean 注入。

### 5.3 新增（order-service）

| 用途 | 类 |
|---|---|
| 启动 | `OrderServiceApplication`（`@EnableScheduling`、`@EnableRabbit`） |
| 认证 | 复制 refund-service 的 `UserAuthRemoteVerifier`、`InternalServiceAuthInterceptor` 配置 |
| Saga | `domain.model.SagaInstance`、`domain.model.SagaStatus`、`domain.repository.SagaInstanceRepository`、`application.saga.OrderSagaOrchestrator`、`infrastructure.persistence.*`、`interfaces.job.OrderSagaRecoveryScheduler` |
| 幂等 | `domain.model.OrderRequest`、`domain.repository.OrderRequestRepository`、`application.idempotency.OrderIdempotencyService`、`infrastructure.persistence.*` |
| 远程 | `infrastructure.remote.CartRemoteAdapter`、`ProductRemoteAdapter`、`UserRemoteAdapter`、`PaymentRemoteAdapter` |

### 5.4 远程适配器契约（复制现有 mall-core 适配器的 REST 路径）

| order-service 端口接口 | 目标服务 | 端点前缀 |
|---|---|---|
| `cc.ivera.cart.application.CartService`（list/selected/clearSelected） | user-service 8083 | `/internal/cart` |
| `cc.ivera.user.application.ShippingAddressService`（getById/defaultOf） | user-service 8083 | `/internal/user/addresses` |
| `cc.ivera.api.product.ProductQueryApi`（getById/findById） | product-service 8084 | `/internal/product/query`、`/internal/product/products` |
| `cc.ivera.product.application.InventoryService`（reserve/commit/release/convertToSold） | product-service 8084 | `/internal/product/inventory` |
| `cc.ivera.payment.domain.gateway.PaymentConfigGateway`、`PaymentOrderQueryApi`、`PaymentOrderCommandApi`、`ChannelOrderStatusApi`、`PaymentCheckoutApi`、`ChannelPaymentQueryApi`、`PaymentSuccessService` | payment-service 8086 | `/internal/payment/**` |

只复制订单实际用到的方法，不整类照搬无关方法。

## 6. 跨服务契约

### 6.1 order-service 提供

- 对外：`/api/checkout/**`、`/api/order-info/**`、`/api/order/**`、`/api/admin/order/**`（契约与现有 Controller 完全一致）。
- 对内：`/internal/order/**`（现有 `OrderInternalController` 路径不变），继续实现
  `OrderQueryApi`、`OrderStatusCommandApi`、`OrderRefundQuotaApi`、`OrderRefundStatusCommandApi`、`OrderPaymentApi`。
- 内部调用必须带 `X-Internal-Service-Token`，空配置失败关闭（沿用现有 `INTERNAL_SERVICE_TOKEN` 约束）。

### 6.2 order-service 消费

见 §5.4。支付/退款对 order 的调用方向不变，只是地址从 8081 变 8085。

### 6.3 公共 API 兼容性

| 变化 | 影响 | 处理 |
|---|---|---|
| 路由从 user-bff/admin-bff 改到 order-service | 前端无感（仍走 8080） | 网关按 §4 顺序新增路由 |
| `POST /api/checkout/orders` 新增必填 `Idempotency-Key` | 唯一调用方是 user-ui | 同步改 user-ui；缺失时返回明确业务错误 |
| payment/refund 的 `order.service.base-url` 默认值 | 仅本地默认值 | 部署时如显式配置需改为 8085 |

## 7. Saga 设计

### 7.1 表结构

```sql
CREATE TABLE t_saga_instance
(
    id             BIGINT IDENTITY(1, 1) NOT NULL,
    saga_no        VARCHAR(64)  NOT NULL,
    biz_type       VARCHAR(32)  NOT NULL,
    biz_no         VARCHAR(64)  NOT NULL,
    status         VARCHAR(16)  NOT NULL,
    current_step   VARCHAR(32),
    payload        CLOB,
    retry_count    INT DEFAULT 0 NOT NULL,
    next_retry_time TIMESTAMP,
    create_time    TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time    TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_saga_instance PRIMARY KEY (id),
    CONSTRAINT uk_saga_instance_biz UNIQUE (biz_type, biz_no)
);
CREATE INDEX idx_saga_instance_status_retry ON t_saga_instance (status, next_retry_time);
```

- `status`：`PROCESSING / SUCCEEDED / FAILED`。
- `biz_type`：P6 仅 `ORDER_CHECKOUT`。
- `biz_no`：订单号（下单前生成，天然可作恢复定位键）。
- `payload`：下单请求摘要（userId、明细、地址 id），用于恢复与审计，不存敏感信息。

### 7.2 编排步骤与补偿

```text
① 独立短事务（REQUIRES_NEW）写入 saga(PROCESSING, step=CREATE_ORDER)
② 下单主事务（保持现状顺序）：
     写 t_order_info + t_order_item
     → 远程 reserveForOrder（幂等锚 = order_item_id）
     → 写 t_local_message（延迟关单）
③ 主事务成功后短事务：saga → SUCCEEDED
④ 任一步失败：
     主事务回滚 → 订单/明细不落库
     afterRollback / catch：releaseReservation(orderNo)（幂等）
     saga → FAILED，记录 current_step 与 retry_count
⑤ 恢复调度 OrderSagaRecoveryScheduler：
     扫描 status=PROCESSING 且 next_retry_time<=now
     - 本地已存在订单 → 视为已提交，CAS 置 SUCCEEDED
     - 不存在 → releaseReservation(orderNo) 后置 FAILED
     - 单条失败只记日志 + 指数退避（next_retry_time），不阻塞同批其它记录
     顺带按批删除 expire_at 过期的 t_order_request
```

补偿动作只有两个：

| 动作 | 幂等依据 | 失败兜底 |
|---|---|---|
| `RELEASE_INVENTORY`（product-service） | `t_inventory_reservation` 状态 CAS + 订单号 | 恢复调度重试；超时关单扫描也会释放 |
| `CANCEL_ORDER`（本地，可选） | 主事务回滚时订单不存在，无需取消 | — |

### 7.3 关键取舍（必须知悉）

1. **不采用计划 §4.1 的「预占先于落单」**：`t_inventory_reservation.order_item_id` 为 `NOT NULL` 且唯一，预占必须拿到已落库的明细 id；若前置需新增 DM8 SEQUENCE 并把 `OrderItemPO` 改成 `IdType.INPUT` 预分配，属于数据库与持久化契约变更。P6 保持「落单事务内预占」，从而继续满足 AGENTS 5.1「库存不足使整个下单事务失败」。该优化列入后续阶段。
2. **远程预占仍在下单主事务内**：这是现状，P6 不改变事务边界；`reserveForOrder` 为内部短调用（连接 3s / 读 10s），不涉及支付渠道。
3. Saga 的价值在于**持久化状态 + 崩溃恢复 + 补偿审计**，而不是替换本地事务。

## 8. 请求幂等设计

### 8.1 表结构

```sql
CREATE TABLE t_order_request
(
    id            BIGINT IDENTITY(1, 1) NOT NULL,
    idem_key      VARCHAR(128) NOT NULL,
    user_id       BIGINT       NOT NULL,
    api           VARCHAR(64)  NOT NULL,
    request_hash  VARCHAR(64)  NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    order_no      VARCHAR(50),
    response_body CLOB,
    expire_at     TIMESTAMP    NOT NULL,
    create_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_order_request PRIMARY KEY (id),
    CONSTRAINT uk_order_request UNIQUE (idem_key, user_id, api)
);
CREATE INDEX idx_order_request_expire ON t_order_request (expire_at);
```

### 8.2 生效范围与流程

- 仅 `POST /api/checkout/orders`，`api = 'POST:/api/checkout/orders'`。
- `Idempotency-Key` 必填（1–128 字符）；缺失直接返回业务错误，不进入下单。
- `request_hash = SHA-256(规范化请求 JSON)`（字段顺序固定、忽略 null 差异）。
- 流程：

```text
获取 Redis 锁 order:idem:{userId}:{api}:{idemKey}（wait 3s, lease 30s）
  ├─ 无记录：INSERT PROCESSING（唯一键兜底）→ 执行下单 → SUCCESS + 回放报文
  ├─ SUCCESS + 同 hash：直接回放 response_body，不重复下单
  ├─ 任意状态 + 不同 hash：拒绝（提示幂等键已被不同请求使用）
  ├─ PROCESSING：返回「请求处理中」业务错误（锁已保证同进程串行）
  └─ FAILED + 同 hash：CAS FAILED→PROCESSING，允许重试
下单失败：saga 标记 FAILED 后，t_order_request 置 FAILED，异常原样返回
```

- 并发验收：同一 `Idempotency-Key` 100 并发 → 只创建 1 个订单，其余请求要么回放成功结果，要么收到「处理中」错误，不得产生第二个订单。
- `expire_at = now + order.request.ttl-hours`（默认 24h），由恢复调度按批清理。

### 8.3 前端改动

`user-ui` 下单请求增加 `Idempotency-Key: crypto.randomUUID()`，每次点击生成一个新键；提交中禁用按钮避免重复点击。

## 9. 数据模型变更

只改 `backend/env/sql/dm8/schema.sql`：

1. 新增 `t_saga_instance`（§7.1）。
2. 新增 `t_order_request`（§8.1）。
3. 在脚本既有清理段加入两张表的 `DROP TABLE IF EXISTS` 守卫，保证可重复执行。
4. `t_order_info`、`t_order_item`、`t_order_shipment`、`t_inventory_reservation` **不改结构**。

## 10. MQ 与后台任务归属

| 组件 | 归属 | 说明 |
|---|---|---|
| `OrderCloseRabbitConfig`（delay/release/failure/parking） | order-service | Queue arguments 保持与现状完全一致，避免 PRECONDITION_FAILED |
| `OrderCloseConsumer` | order-service | MANUAL ACK + Spring Retry + Failure DLQ |
| `PaymentSucceededConsumer`（`payment.succeeded.order.queue`） | order-service | 去重 → 订单推进/晚到支付事件 → ACK |
| `TimeoutOrderCloseScheduler` | order-service | DB 驱动兜底 |
| `MockLogisticsSimulationJob` | order-service | 模拟物流推进 |
| `OrderSagaRecoveryScheduler`（新增） | order-service | Saga 恢复 + 幂等记录清理 |
| `LocalMessageSendJob`（Outbox 中继） | **仍在 user-bff** | order-service 配置 `local-message.relay-enabled=false` |

- order-service：`@EnableScheduling`、`@EnableRabbit`、`spring.rabbitmq.listener.simple.auto-startup=true`。
- user-bff：保留 `@EnableScheduling`/`@EnableRabbit` 仅供 Outbox 中继。
- admin-bff：保持 `auto-startup=false`，不开启 Scheduling。
- 所有消费者继续遵守 AGENTS 第 6 节「业务 → 去重回写 → basicAck」顺序。

## 11. 网关与前端

### 11.1 网关新增路由（顺序敏感）

```text
1. 退款/取消（现有，含 /api/order/*/cancel）
2. /api/admin/order/**            → order-service:8085
3. /api/admin/**、/api/reconciliation/** → admin-bff:8082
4. 支付（现有）
5. /api/checkout/**、/api/order-info/**、/api/order/** → order-service:8085
6. /api/**                        → user-bff:8081
```

`/api/order/*/cancel` 必须继续命中第 1 条（退款服务），因此 order 路由放在退款之后。

### 11.2 前端

- 两个前端仍访问 `http://localhost:8080`，无 Vite 代理改动。
- user-ui 仅新增 `Idempotency-Key`；admin-ui 不变。

## 12. 配置变更

order-service `application.yml`（新建）：

```yaml
server.port: 8085
spring.application.name: mall-order-service
spring.rabbitmq.listener.simple.acknowledge-mode: manual
spring.rabbitmq.listener.simple.default-requeue-rejected: false
local-message.relay-enabled: false
user.service.base-url: http://127.0.0.1:8083
product.service.base-url: http://127.0.0.1:8084
payment.service.base-url: http://127.0.0.1:8086
payment.order.expire-minutes: 15
payment.order.timeout-scan-ms: 60000
order.saga.recovery-delay-ms: 300000
order.request.ttl-hours: 24
```

- payment-service / refund-service：`order.service.base-url` 默认值 `http://127.0.0.1:8081` → `http://127.0.0.1:8085`。
- user-bff / mall-core：删除仅被订单使用的配置（`payment.order.expire-minutes`、`payment.order.timeout-scan-ms`、`logistics.mock.*`）；删除前逐个确认引用，仍被退款/支付拓扑使用的键保留。

## 13. 测试计划

### 13.1 迁移（7 个类，保持原断言）

`CheckoutServiceImplTest`、`OrderAggregateTest`、`OrderPOConvertersTest`、`OrderCloseRabbitConfigTest`、`OrderCloseConsumerTest`、`PaymentSucceededConsumerTest`、`TimeoutOrderCloseSchedulerTest`。

### 13.2 新增

| 测试类 | 覆盖 |
|---|---|
| `OrderIdempotencyServiceTest` | 同键同哈希回放；同键不同哈希拒绝；100 并发只下单 1 次（内存仓库 + `ReentrantLock` 假锁）；FAILED 可重试；过期清理 |
| `OrderSagaOrchestratorTest` | 成功置 SUCCEEDED；预占失败 → release + FAILED；落单失败 → FAILED 且无残留；恢复调度对「已落单/未落单」两种状态收敛；单条异常不阻塞 |
| `OrderSagaRecoverySchedulerTest` | 扫描条件、退避、批量清理不中断 |
| `OrderInternalControllerTest` | `/internal/order/**` 关键端点参数与响应不变 |
| `OrderRemoteAdapterTest` | cart/product/user/payment 适配器的路径、错误解包与 token 头 |
| `OrderContextBoundaryTest` | ArchUnit：`cc.ivera.order` 不依赖任何其它上下文的 `infrastructure` / `application.impl`，不依赖 `mall-core` 包 |

### 13.3 验收用例（对应计划要求）

1. 预占失败 → 不产生有效订单，库存不变，release 被调用。
2. 落单失败 → saga FAILED，无库存预占残留。
3. 支付超时 → 关单扫描走「查渠道/查成交 → CAS 关单 → release」原链路。
4. 支付成功但订单已关 → 不改订单，发 `LatePaymentArrived`。
5. 同一 `Idempotency-Key` 并发 100 次 → 1 个订单。
6. 同键不同 `requestHash` → 拒绝。

### 13.4 回归命令

```powershell
cd backend
mvn test

cd ../user-ui
npm run test:logic
npm run build

cd ../admin-ui
npm run build
```

## 14. 文档同步

| 文档 | 需要更新 |
|---|---|
| `README.md` | 新增 order-service 端口/启动、`Idempotency-Key`、测试基线 |
| `CODE_INTRO.md` | 拓扑图、模块表、订单链路（Saga/幂等）、MQ 与定时归属、测试基线 |
| `AGENTS.md` | 模块清单、端口、网关路由、后台任务归属、测试基线、表所有权 |
| `backend/docs/RABBITMQ_OPERATIONS.md` | 关单/支付事件拓扑归属改为 order-service；迁移与冒烟步骤 |
| `microservice_split_plan.md` | P6 完成标记与偏差记录 |

## 15. 回滚

1. 停止 order-service，网关删除 P6 新增路由。
2. 部署拆分前制品（订单实现仍在 mall-core/BFF）。
3. payment/refund 的 `order.service.base-url` 改回 8081。
4. `t_order_request`、`t_saga_instance` 可保留（旧代码不读取），无需回滚数据。

## 16. 风险与偏差

| 项 | 说明 | 处理 |
|---|---|---|
| 计划要求网关强制 `Idempotency-Key` | 网关不解析业务体，`requestHash` 属订单语义 | 改为 order-service 强制校验；spec 记录偏差 |
| 计划 §4.1 预占先于落单 | 需要预分配 `order_item_id` | P6 不改，§7.3 记录 |
| `CLOB` 在 DM8 + MyBatis-Plus 的映射 | 响应报文可能超过 4000 字符 | 实现时先用最小集成验证；若驱动不兼容改 `VARCHAR(8000)` |
| 网关路由顺序错误 | `/api/admin/order/**` 可能被 admin-bff 抢先 | 在 T6 用路由断言测试 + 本地冒烟 |
| 队列参数变更 | RabbitMQ 不允许原地修改 Queue arguments | 复用现有常量，不改 TTL/DLX |
| admin 订单控制器归属 | 迁入 order-service 与 P5 admin refund 一致 | 不回退到 admin-bff 远程聚合 |

## 17. 验收标准

- [ ] `mall-order-service` 独立启动在 8085，`/internal/order/**` 可用。
- [ ] 订单四类对外路由均经网关命中 order-service；取消订单仍命中退款服务。
- [ ] `mall-core` 无 `cc.ivera.order.**`；order-service 不依赖 `mall-core`。
- [ ] `t_order_request`、`t_saga_instance` 已进入 `schema.sql` 且可重复执行。
- [ ] 幂等验收用例 5、6 通过。
- [ ] 补偿验收用例 1–4 通过。
- [ ] `mvn test`、`user-ui npm run test:logic`、两个前端 `npm run build` 全部通过。
- [ ] 五份文档与代码一致，测试基线已更新。
