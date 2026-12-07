# P4b 实施任务（payment 物理抽取）

> 规格：[spec.md](../../spec/p4b-payment-service/spec.md)。按顺序执行；同一文件不得并行修改。
> 每个任务完成后先跑该任务的定向编译/测试，再进入下一个；T8 做全量回归与文档同步。
> 编译/测试前必须设置：`$env:JAVA_HOME='D:\develop\java\jdk25.0.5_0'; $env:Path="$env:JAVA_HOME\bin;$env:Path;"`

## 依赖关系

```text
T1 ──┬─→ T2 ──┬─→ T4 ──┬─→ T6 ──→ T8
     │        ├─→ T5 ──┘
     └─→ T3 ──┘
```

- T1 先拆模块与共享库，保证后续所有模块可编译。
- T2、T3 依赖 T1；T4 依赖 T2/T3；T5 依赖 T2；T6 依赖 T4/T5；T8 依赖全部。

---

## T1 模块骨架与共享库

**改动**

- `backend/pom.xml`：新增 `<module>mall-api-order</module>`、`mall-api-payment`、`mall-infra`、`mall-payment-service`，补 `dependencyManagement`。
- 新建 `mall-api-order/pom.xml`，搬迁 spec 4.1 列出的 `OrderInfo`、4 个 order 枚举、`PayStatus`、`OrderStatusCommandApi`；新增 `OrderPaymentApi`。
- 新建 `mall-api-payment/pom.xml`，搬迁 spec 4.2 列出的契约、模型、枚举、DTO/VO、`PaymentConfigGateway`、`PaymentEventRabbitConfig`、微信通知验签支持类。
- 新建 `mall-infra/pom.xml`，搬迁 spec 4.3 列出的 mq/lock/util 与 `LocalMessageMapper.xml`。
- 新建 `mall-payment-service/pom.xml`（暂为空模块骨架）。
- `mall-core/pom.xml` 增加对 `mall-api-order`、`mall-api-payment`、`mall-infra` 的依赖。

**完成标准**

- [x] 四个新模块可被 Maven 识别。
- [x] `mall-api-order`、`mall-api-payment`、`mall-infra` 编译通过。
- [x] `mall-core` 编译通过（此阶段 payment 实现仍在 mall-core，允许暂时重复定义前先只搬家不删除，确认无重复类）。
- [x] 无包名变化，无业务逻辑改动。

**验证**

```powershell
cd backend
mvn -pl mall-common,mall-api-order,mall-api-payment,mall-infra -am -DskipTests package
mvn -pl mall-core -am -DskipTests compile
```

> 注意：搬迁后必须先确认源文件已从 mall-core 删除，避免同包同名类被两个模块同时提供。

---

## T2 payment-service 主实现搬迁

**改动**

- 将 mall-core 中除 `cc.ivera.payment.infrastructure.remote.*` 外的全部 `cc.ivera.payment` 实现（application/domain/repository/infrastructure/interfaces 支持类）迁入 `mall-payment-service`。
- 新增 `cc.ivera.paymentservice.PaymentServiceApplication`（`scanBasePackages="cc.ivera"`、`@EnableScheduling`，不开启 `@EnableRabbit`）。
- 新增 `application.yml`：端口 8086、DM8、Redis、RabbitMQ、`internal.service.*`、`order.service.base-url`、`local-message.relay-enabled: false`。
- 迁移 payment 相关测试（`PaymentSuccessServiceImplTest`、`PaymentDealConverterTest`、`PaymentOrderAggregateTest`）。
- 迁移 payment 专属 Maven 依赖（支付宝/微信 SDK、POI、压缩库等）；mall-core 删除随之不再使用的依赖。

**完成标准**

- [x] `mall-payment-service` 编译通过。
- [x] `mall-core` 中不再有 `cc.ivera.payment` 的 persistence/application 实现类。
- [x] payment 测试在 payment-service 通过。
- [x] payment-service 启动类不扫描到 mall-core（模块不依赖 mall-core）。

**验证**

```powershell
cd backend
mvn -pl mall-payment-service -am -DskipTests compile
mvn -pl mall-payment-service -am -Dtest=PaymentSuccessServiceImplTest,PaymentDealConverterTest,PaymentOrderAggregateTest test
```

---

## T3 order 契约与双向内部接口

**改动**

- mall-core：`OrderInfoServiceImpl implements OrderPaymentApi`（四个读/建单方法直接复用现有实现）。
- mall-core：新增 `cc.ivera.order.interfaces.OrderInternalController`（`/internal/order/**`，spec 5.3）。
- mall-payment-service：新增 `cc.ivera.payment.infrastructure.remote.OrderServiceRemoteAdapter`（实现 `OrderPaymentApi`、`OrderStatusCommandApi`）。
- payment 内所有 `OrderInfoService` 注入替换为 `OrderPaymentApi`；所有 `OrderStatusCommandApi` 调用保持接口调用。
- payment 内 `OrderStatus`/`OrderInfo` 的 import 保持原包名（已由 `mall-api-order` 提供）。

**完成标准**

- [x] payment 包内无 `cc.ivera.order.application` 引用。
- [x] payment 包内无 `cc.ivera.order.domain.repository` 引用。
- [x] `OrderServiceRemoteAdapterTest` 覆盖读单/建单/保存 codeUrl/查状态/关单。
- [x] mall-core 编译通过。

**验证**

```powershell
cd backend
mvn -pl mall-payment-service -am -Dtest=OrderServiceRemoteAdapterTest test
mvn -pl mall-core -am -DskipTests compile
```

---

## T4 mall-core 远程适配器与 Controller 归属

**改动**

- 删除 `cc.ivera.payment.infrastructure.gateway.PaymentInternalApiAdapter`、`PaymentChannelRefundInternalApiAdapter`。
- 新增 `cc.ivera.payment.infrastructure.remote.PaymentOrderRemoteAdapter`、`PaymentChannelRefundRemoteAdapter`、`PaymentConfigRemoteAdapter`、`PaymentSuccessRemoteAdapter`、`ChannelPaymentQueryRemoteAdapter`、`ChannelOrderStatusRemoteAdapter`。
- payment-service：新增 `PaymentInternalController`（spec 5.1）。
- 将 `PaymentConfigController`、`PaymentAppController`、`PaymentChannelController`、`WxPayV2Controller`、`WxPayController`、`AliPayController` 迁入 payment-service，并剔除退款相关端点。
- user-bff：新增 `WxPayRefundNotifyController`、`PaymentRefundQueryController`。
- `application-core.yml` 增加 `payment.service.base-url`；payment-service 增加 `order.service.base-url`。

**完成标准**

- [x] `PaymentInternalControllerTest` 通过。
- [x] mall-core / user-bff / admin-bff 编译通过。
- [x] user-bff 中不再有支付回调/支付配置 Controller。
- [x] 退款通知与退款查询路径仍由 user-bff 提供。

**验证**

```powershell
cd backend
mvn -pl mall-payment-service -am -Dtest=PaymentInternalControllerTest test
mvn -pl mall-core,mall-user-bff,mall-admin-bff -am -DskipTests compile
```

---

## T5 网关、鉴权与配置

**改动**

- `mall-gateway/src/main/resources/application.yml`：按 spec 第 6 节加入退款专用路由与 payment 直连路由，顺序在 user-bff 兜底路由之前。
- payment-service：`InternalServiceAuthInterceptor` / `InternalServiceWebConfig`；`UserAuthRemoteVerifier implements AccessTokenVerifier`（调 `/internal/user/auth/verify`）。
- `mall-infra` 的 `LocalMessageSendJob` 增加 `@ConditionalOnProperty` 开关。
- payment-service 的 `local-message.relay-enabled: false`、`spring.rabbitmq.listener.simple.auto-startup: false`。

**完成标准**

- [x] `/api/payment-*` 与支付回调路径可按路由顺序正确分流。
- [x] `/internal/**` 无 token 返回 401/403，带正确 token 可访问（已启动 payment-service 实测：无 token 401、带 token 200）。
- [x] payment-service 的公有 `/api/**` 仍复用 `AuthInterceptor` 规则（`/notify` 公开、`/api/payment-*` 需管理员）。
- [x] payment-service 不参与 `@RabbitListener` 消费，也不执行发件箱扫描。

**验证**

```powershell
cd backend
mvn -pl mall-gateway,mall-payment-service -am -DskipTests package
```

---

## T6 边界与回归测试

**改动**

- mall-core `ContextBoundaryTest`：移除 payment 实现相关规则，保留 order/refund/bill 规则。
- 新增 `mall-payment-service` 的 ArchUnit 测试：`cc.ivera.payment.domain` 不依赖 Spring/MyBatis；`cc.ivera.payment` 不依赖 `cc.ivera.order.infrastructure` / `cc.ivera.refund`。
- 迁移 `PaymentEventRabbitConfigTest` 至 `mall-api-payment`。
- 修正所有受搬迁影响的测试 import（类型包名不变，仅模块位置变化）。

**完成标准**

- [x] 后端全量 `mvn test` 通过。
- [x] 测试类/用例总数记录，用于 T8 更新文档（55 个测试类、269 个用例）。
- [x] 无跳过或禁用测试。

**验证**

```powershell
cd backend
mvn test
```

---

## T7 前端与端到端冒烟（不新增自动化）

**改动**

- 不修改前端代码；只确认无接口路径变化。

**完成标准**

- [x] `user-ui` 的逻辑测试与构建通过。
- [x] `admin-ui` 构建通过。
- [ ] 手工冒烟路径：native 下单 → 支付回调 → 订单支付成功；重复支付 → 冲正单；退款通知 → 退款状态回写；支付配置读取/刷新。
  - 本地已完成的替代验证：payment-service 可启动；`/internal/payment/config/apps` 无 token 401、带 token 200；`/api/payment-config/apps` 无 token 401；`/api/wx-pay/native/notify` 属公开路径。真实渠道回调需可公网回调的商户环境，本环境未执行。

**验证**

```powershell
cd user-ui
npm run test:logic
npm run build
cd ..\admin-ui
npm run build
```

---

## T8 文档同步

**改动**

- `README.md`：端口、启动顺序、环境变量、测试命令、表数量。
- `CODE_INTRO.md`：服务拓扑、payment 写入边界、内部契约、网关顺序、发件箱单扫描方。
- `backend/docs/RABBITMQ_OPERATIONS.md`：payment 事件发布方/扫描方的迁移与回滚。
- `AGENTS.md`：模块清单、端口 8086、payment 独占写入、后台任务约束、测试基线。
- `spec/superpowers/plan/microservice-split/plan.md`：P4 全部完成，下一步 P5 refund。

**完成标准**

- [x] 文档无“计划中但未实现”的表述。
- [x] 测试基线为实测值。
- [x] `git diff --check` 无实质问题。

**验证**

```powershell
cd backend
mvn test
cd ..\user-ui
npm run test:logic
git diff --check
```
