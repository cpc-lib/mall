# P7 bill-service 拆分规格

> 阶段目标：把账单核对上下文从 `mall-core` / `mall-admin-bff` 物理抽取为独立部署的 `mall-bill-service`（8088），使账单域只通过内部契约读取支付账与退款账，不直连 payment/refund 数据库。
>
> 依据：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 2、3、7 节；[AGENTS.md](../../../../AGENTS.md) 第 1、4、5.5、7、8、9 节。

## 1. 目标

1. `cc.ivera.bill.**` 全部迁入 `mall-bill-service`，该服务是 `t_bill_import`、`t_bill_record`、`t_bill_reconcile_discrepancy` 的唯一写者。
2. `ReconciliationController` 从 `mall-admin-bff` 迁入 bill-service，对外路径 `/api/reconciliation/**` 与请求/响应契约完全不变。
3. 账单域读取平台支付账、退款账只经内部 HTTP 契约（`/internal/payment/**`、`/internal/refund/**`），不访问 `t_payment_order`、`t_refund_order`。
4. `mall-core` 不再包含任何 `cc.ivera.bill.**` 与账单 Mapper XML；bill-service 不依赖 `mall-core`。
5. 日切口径、逐笔匹配、`balanced=true` 判定逻辑完全不变，仅改变部署位置与依赖获取方式。

## 2. 非目标

1. 不改账单核对算法、匹配键、差异类型、状态机与 API 响应结构。
2. 不新增账单表、不修改 `schema.sql`（`t_bill_*` 结构保持不变）。
3. 不引入 MQ、定时任务或 Outbox：账单域没有消费者与后台扫描。
4. 不做物理分库；bill-service 与 payment/refund/order 服务仍同库同 schema。
5. 不重构 `mall-core` 中仅供两个 BFF 使用的其它远程适配器（user/product/cart/payment）。
6. 不改前端页面与请求方式。

## 3. 现状与差距

| 项 | 现状 | P7 目标 |
|---|---|---|
| 账单实现位置 | `mall-core` 的 `cc.ivera.bill.**`（41 个 Java 文件） | `mall-bill-service` |
| 账单 Controller | `mall-admin-bff` 的 `cc.ivera.bill.interfaces.ReconciliationController` | bill-service |
| 网关路由 | `/api/reconciliation/**` 与 `/api/admin/**` 一起指向 admin-bff:8082 | `/api/reconciliation/**` 单独指向 bill-service:8088 |
| 平台支付账读取 | `cc.ivera.api.payment.PaymentOrderQueryApi`（mall-core 适配器） | bill-service 自持适配器，指向 `/internal/payment/orders/**` |
| 平台退款账读取 | `cc.ivera.api.refund.RefundLedgerQueryApi`（mall-core 的 `RefundLedgerRemoteAdapter`） | 适配器迁入 bill-service |
| 鉴权 | admin-bff 由 mall-core 引入 `UserServiceRemoteAdapter`（实现 `AccessTokenVerifier`） | bill-service 复制 `UserAuthRemoteVerifier`（订单/退款/支付服务同款） |
| 依赖 | 账单通过 mall-core 间接携带全部适配器 | bill-service 只依赖 `mall-common`、`mall-api-payment`、`mall-api-refund`、`mall-infra` |

## 4. 目标拓扑

```text
user-ui / admin-ui
      │ http://localhost:8080
mall-gateway :8080
      ├─ 退款/订单取消              → mall-refund-service  :8087
      ├─ /api/admin/order/**        → mall-order-service   :8085
      ├─ /api/reconciliation/**     → mall-bill-service    :8088   ← 新增
      ├─ /api/admin/**              → mall-admin-bff       :8082
      ├─ 支付回调/配置/收银台        → mall-payment-service :8086
      ├─ /api/checkout|order-info|order/** → mall-order-service :8085
      └─ 其余 /api/**               → mall-user-bff        :8081
```

| 服务 | 端口 | P7 后职责 |
|---|---|---|
| gateway | 8080 | 新增 bill 路由；从 admin-bff 路由移除 `/api/reconciliation/**` |
| admin-bff | 8082 | 保留商品/用户/库存等管理端 Controller；**不再承载对账**，仍依赖 mall-core |
| bill-service | 8088 | 账单导入、对账、差异查询与人工处理；读平台账经内部契约 |
| payment-service | 8086 | 不变 |
| refund-service | 8087 | 不变 |

bill-service 内包结构：`cc.ivera.bill.{interfaces,application,domain,infrastructure}`，遵守 AGENTS 第 4 节依赖方向。

## 5. 文件搬迁清单

### 5.1 `mall-core` → `mall-bill-service`（整包迁出）

| 层 | 内容 |
|---|---|
| application | `BillReconcileService`、`impl.BillReconcileServiceImpl`、`dto.ResolveDiscrepancyRequest`、`parser.ParsedBill`、`parser.WxTradeBillParser`、`vo.*`（8 个） |
| domain | `enums.*`（6 个）、`model.*`（7 个）、`repository.*`（3 个） |
| infrastructure | `persistence.po/mapper/converter/repository.*`（12 个） |
| resources | `mapper/BillImportMapper.xml`、`BillRecordMapper.xml`、`BillReconcileDiscrepancyMapper.xml` |
| test | `BillReconcileServiceImplTest`、`WxTradeBillParserTest`、`BillPOConvertersTest`、`RefundLedgerRemoteAdapterTest` |

### 5.2 `mall-admin-bff` → `mall-bill-service`

- `cc.ivera.bill.interfaces.ReconciliationController` 原样迁移（包名、路径、注解、方法签名不变）。

### 5.3 新增 / 改造（bill-service）

| 用途 | 类 | 说明 |
|---|---|---|
| 启动 | `cc.ivera.billservice.BillServiceApplication` | `scanBasePackages=cc.ivera`；**不开启** `@EnableScheduling` / `@EnableRabbit` |
| 鉴权 | `cc.ivera.bill.security.UserAuthRemoteVerifier` | 复制 order-service 同名实现，实现 `AccessTokenVerifier`，POST `/internal/user/auth/verify-access-token` |
| 支付账适配 | `cc.ivera.bill.infrastructure.remote.PaymentLedgerRemoteAdapter` | 实现 `PaymentOrderQueryApi`，指向 `/internal/payment/orders`；包从 mall-core 的 `cc.ivera.payment.infrastructure.remote` 改为账单上下文 |
| 退款账适配 | `cc.ivera.bill.infrastructure.remote.RefundLedgerRemoteAdapter` | 从 mall-core 迁入并改包，实现 `RefundLedgerQueryApi`，逻辑不变 |

`BillReconcileServiceImpl` 仅依赖 `PaymentOrderQueryApi` / `RefundLedgerQueryApi` 接口，适配器换包与换模块对其源码零改动。

### 5.4 `mall-core` 清理

- 删除 `cc.ivera.bill.**`、3 个账单 Mapper XML、上述 4 个测试类。
- 删除 `cc.ivera.refund.infrastructure.remote.RefundLedgerRemoteAdapter`（只有账单使用）。
- 删除 `pom.xml` 中 Apache POI 与 `commons-compress`（仅账单解析使用）。
- 保留 `cc.ivera.payment/product/user/cart.infrastructure.remote`、`OpenApiConfig`、`RedissonConfig`、`InternalService*`、`OversoldException`、`Money`。
- 逐个确认 `application-core.yml` 中 `refund.service.*` 是否仍有引用；无引用则删除，有引用则保留。

## 6. 跨服务契约

### 6.1 bill-service 提供

- 对外：`/api/reconciliation/**`，与现有 `ReconciliationController` 完全一致：
  `POST /bill/upload`、`POST /imports/{importNo}/reconcile`、`GET /imports`、`GET /imports/{importNo}`、
  `GET /imports/{importNo}/summary`、`GET /imports/{importNo}/records`、
  `GET /imports/{importNo}/discrepancies`、`GET /discrepancies/{id}/drilldown`、
  `POST /discrepancies/{id}/resolve`。
- `/api/reconciliation/**` 继续由 `AuthInterceptor` 强制登录 + `ROLE_ADMIN`（`mall-common` 现有规则）。

### 6.2 bill-service 依赖

| 方向 | 契约 | 端点 |
|---|---|---|
| payment-service 8086 | `PaymentOrderQueryApi` | `GET/POST /internal/payment/orders/**` |
| refund-service 8087 | `RefundLedgerQueryApi` | `GET /internal/refund/ledger`、`/internal/refund/ledger/success` |
| user-service 8083 | `AccessTokenVerifier`（远程鉴权） | `POST /internal/user/auth/verify-access-token` |

所有内部调用携带 `X-Internal-Service-Token`，空配置失败关闭。

### 6.3 兼容性

| 变化 | 影响 | 处理 |
|---|---|---|
| `/api/reconciliation/**` 由 admin-bff 改到 bill-service | 前端无感（仍走 8080） | 网关新增更具体路由，并从 admin-bff 路由移除该 pattern |
| bill-service 独立进程 | 部署需新增 8088 进程与配置 | README/CODE_INTRO 同步 |
| 适配器换包 | 仅服务内部，不影响外部契约 | 迁移测试同步 |

## 7. 配置

新建 `mall-bill-service/src/main/resources/application.yml`：

```yaml
server.port: ${SERVER_PORT:8088}
spring.application.name: mall-bill-service
spring.jackson.date-format: yyyy-MM-dd HH:mm:ss
spring.jackson.time-zone: GMT+8
spring.rabbitmq.host: ${RABBITMQ_HOST:127.0.0.1}
spring.rabbitmq.port: ${RABBITMQ_PORT:5672}
spring.rabbitmq.username: ${RABBITMQ_USERNAME:mall}
spring.rabbitmq.password: ${RABBITMQ_PASSWORD:...}
spring.rabbitmq.listener.simple.auto-startup: false   # 账单域无消费者
spring.data.redis.*                                   # 分布式锁
spring.datasource.*                                   # DM8
mybatis-plus.mapper-locations: classpath:mapper/*.xml
internal.service.token: ${INTERNAL_SERVICE_TOKEN:}
payment.service.base-url: ${PAYMENT_SERVICE_BASE_URL:http://127.0.0.1:8086}
refund.service.base-url: ${REFUND_SERVICE_BASE_URL:http://127.0.0.1:8087}
user.service.base-url: ${USER_SERVICE_BASE_URL:http://127.0.0.1:8083}
local-message.relay-enabled: false                     # 不扫描 Outbox
```

依赖清单：`mall-common`、`mall-api-payment`、`mall-api-refund`、`mall-infra`、`spring-boot-starter-web`、`spring-boot-starter-validation`、`spring-boot-starter-data-redis`、`mybatis-plus-spring-boot3-starter`、`DmJdbcDriver18`、`springdoc`、`lombok`、`poi-ooxml 5.2.5`、`commons-compress 1.26.1`、测试依赖（含 ArchUnit）。**不依赖 `mall-core`**。

## 8. 测试计划

### 8.1 迁移（断言不变）

| 测试类 | 用例数（现状） |
|---|---|
| `BillReconcileServiceImplTest` | 保持原用例 |
| `WxTradeBillParserTest` | 保持原用例 |
| `BillPOConvertersTest` | 保持原用例 |
| `RefundLedgerRemoteAdapterTest` | 3 |

### 8.2 新增

| 测试类 | 覆盖 |
|---|---|
| `BillContextBoundaryTest` | ArchUnit：bill 不依赖 payment/refund 的 `infrastructure` / `interfaces` / `domain.repository`；domain 不依赖 Spring/MyBatis；application 不反向依赖 interfaces |
| `PaymentLedgerRemoteAdapterTest` | 支付账 5 条查询路径、请求体字段、`R` 解包与错误映射 |

### 8.3 验收用例

1. 迁移后的 `BillReconcileServiceImplTest` 全绿，`balanced=true` 判定断言逐条保持。
2. `mvn -pl mall-bill-service -am test` 通过。
3. `mvn test` 全量通过。
4. `rg "cc\.ivera\.bill" backend/mall-core backend/mall-admin-bff` 无结果。
5. `mvn -pl mall-bill-service dependency:tree` 中无 `mall-core`。
6. 网关路由顺序：退款 → admin order → **bill** → admin-bff → payment → order → user-bff。

## 9. 文档同步

| 文档 | 需要更新 |
|---|---|
| `README.md` | 模块清单、8088 端口与启动方式、测试基线 |
| `CODE_INTRO.md` | 拓扑图、账单服务职责与依赖、数据所有者、测试基线 |
| `AGENTS.md` | 模块/端口/网关路由、表所有权、后台任务归属、`mall-core` 职责、测试基线 |
| `microservice_split_plan.md` | P7 完成标记与偏差记录 |
| `backend/docs/RABBITMQ_OPERATIONS.md` | 无 MQ 变化，不改 |

## 10. 回滚

1. 停止 bill-service，网关移除 `/api/reconciliation/**` → 8088 路由，恢复 admin-bff 路由中的该 pattern。
2. 部署拆分前制品（账单仍在 mall-core / admin-bff）。
3. 无数据库变更，无需数据回滚。

## 11. 风险与偏差

| 项 | 说明 | 处理 |
|---|---|---|
| `PaymentOrderQueryApi` 共 8 个查询方法，账单只用 5 个 | 复用既有契约优于另造窄接口 | 适配器实现完整接口（与 order/refund 服务现有做法一致），其中 3 个方法账单当前未使用，记录为已知冗余 |
| bill-service 鉴权 Bean | `AuthInterceptor` 依赖 `AccessTokenVerifier` | 复制 `UserAuthRemoteVerifier`，配置 `user.service.base-url` |
| 组件扫描 `cc.ivera` | 是否会把 mall-core 带进来 | bill-service 不依赖 mall-core，依赖树验证 |
| RabbitMQ 拓扑重复声明 | `mall-api-payment` 的 `PaymentEventRabbitConfig` 会被扫描 | 参数与现有服务一致，不会 `PRECONDITION_FAILED`；`auto-startup=false` |
| 账单上传是 multipart | 网关默认透传 | 不新增 filter，冒烟覆盖上传 |
| 运行时冒烟环境 | 本机可能无 DM8/Redis/RabbitMQ | 与 P5/P6 一致，标注待有中间件环境补做 |

## 12. 验收标准

- [x] `mall-bill-service` 独立构建通过；8088 启动冒烟待有 DM8/Redis/RabbitMQ 环境补做。
- [x] `/api/reconciliation/**` 经网关命中 bill-service；`/api/admin/**` 其余路径仍命中 admin-bff（路由配置已调整并完成网关构建）。
- [x] `mall-core` 无 `cc.ivera.bill.**` 与账单 Mapper XML；bill-service 依赖树无 `mall-core`。
- [x] 账单域不读写 `t_payment_order` / `t_refund_order`，只经内部契约读取。
- [x] 迁移测试断言不变且全绿；新增边界/适配器测试通过。
- [x] `mvn test`、`user-ui npm run test:logic`、两个前端 `npm run build` 通过。
- [x] 四份文档（README、CODE_INTRO、AGENTS、拆分计划）与代码一致，测试基线已更新。
