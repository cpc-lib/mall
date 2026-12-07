# P6 order-service 任务清单

> 每完成一项即勾选对应复选框，并在提交前执行该项「验证」。全部完成后跑 §13.4 全量回归。
> 规格见 [spec.md](../../spec/p6-order-service/spec.md)。

## T1 模块骨架与运行配置

- [x] 在 `backend/pom.xml` 的 `<modules>` 注册 `mall-order-service`（放在 `mall-refund-service` 之后）。
- [x] 新建 `backend/mall-order-service/pom.xml`，依赖：`mall-common`、`mall-api-order`、`mall-api-payment`、`mall-api-product`、`mall-api-user`、`mall-infra`；**不依赖 `mall-core`**。
- [x] 新建 `OrderServiceApplication`（`@EnableScheduling`、`@EnableRabbit`、`scanBasePackages=cc.ivera`）。
- [x] 复制 refund-service 的 `UserAuthRemoteVerifier`、`InternalServiceAuthInterceptor` 与 Web 配置，适配 `/api/**` 与 `/internal/**`。
- [x] 新建 `application.yml`：端口 8085、RabbitMQ manual ack/retry、Redis、DM8、`local-message.relay-enabled=false`、各服务 base-url、`payment.order.*`、`logistics.mock.*`、`order.saga.recovery-delay-ms`、`order.request.ttl-hours`。

**完成标准**：模块可 `mvn -pl mall-order-service -am compile`；启动类无循环依赖；`/internal/**` 无 token 时拒绝。
**验证**：`mvn -pl mall-order-service -am -Dmaven.test.skip=true package`。

## T2 订单领域与持久化搬迁

- [x] 将 `mall-core` 的 `cc.ivera.order.application/domain/infrastructure/interfaces` 迁入 `mall-order-service`（按 §5.1）。
- [x] 迁移 `OrderInfoMapper.xml`、`OrderItemMapper.xml`、`OrderShipmentMapper.xml`，核对 namespace 与 `mybatis-plus.mapper-locations`。
- [x] 确认 `cc.ivera.order.domain` 不出现 Spring / MyBatis-Plus / infrastructure 引用。
- [x] 删除 `mall-core` 中的对应源文件与 XML（在 T8 统一校验无残留）。

**完成标准**：order-service 能编译通过；Mapper 扫描到 3 个 XML；领域层无框架依赖。
**验证**：`mvn -pl mall-order-service -am -Dmaven.test.skip=true compile`。

## T3 远程适配器

- [x] 新增 `CartRemoteAdapter`：`list/selected/clearSelected`，指向 `/internal/cart`。
- [x] 新增 `UserRemoteAdapter`：`ShippingAddressService.getById/defaultOf`，指向 `/internal/user/addresses`。
- [x] 新增 `ProductRemoteAdapter`：`ProductQueryApi.getById/findById`、`InventoryService.reserveForOrder/commitReservation/releaseReservation/convertToSoldOnReceipt`，指向 `/internal/product`。
- [x] 新增 `PaymentRemoteAdapter`：`PaymentConfigGateway`、`PaymentOrderQueryApi`、`PaymentOrderCommandApi`、`ChannelOrderStatusApi`、`PaymentCheckoutApi`、`ChannelPaymentQueryApi`、`PaymentSuccessService` 中订单实际使用的方法，指向 `/internal/payment/**`。
- [x] 所有适配器统一 `X-Internal-Service-Token` 与 `R` 解包/异常映射。

**完成标准**：`cc.ivera.order` 内不再 import 其它上下文的 `infrastructure`/`application.impl`；适配器方法签名与现有调用点一致。
**验证**：`mvn -pl mall-order-service -am -Dmaven.test.skip=true compile` + `OrderRemoteAdapterTest`。

## T4 下单 Saga

- [x] `schema.sql` 新增 `t_saga_instance`（§7.1）并加 DROP 守卫。
- [x] 新增 `SagaInstance`、`SagaStatus`、`SagaInstanceRepository` 及 infrastructure 实现（PO/Mapper/Converter/RepositoryImpl）。
- [x] 新增 `OrderSagaOrchestrator`：独立短事务写 saga → 主事务落单/预占/outbox → 成功置 SUCCEEDED → 失败 release 并置 FAILED。
- [x] 新增 `OrderSagaRecoveryScheduler`：扫描 PROCESSING、按本地订单是否存在收敛、指数退避、单条异常不阻塞；顺带清理过期 `t_order_request`。
- [x] 将 `CheckoutServiceImpl` 接入编排，业务返回与异常语义保持不变。

**完成标准**：4 条补偿路径（预占失败、落单失败、支付超时、支付成功但订单已关）均有通过的测试；恢复调度单条失败不影响同批。
**验证**：`mvn -pl mall-order-service test -Dtest=OrderSagaOrchestratorTest,OrderSagaRecoverySchedulerTest,TimeoutOrderCloseSchedulerTest,PaymentSucceededConsumerTest`。

## T5 下单幂等

- [x] `schema.sql` 新增 `t_order_request`（§8.1）并加 DROP 守卫。
- [x] 新增 `OrderRequest`、`OrderRequestRepository` 与 infrastructure 实现。
- [x] 新增 `OrderIdempotencyService`：Redis 锁 + 唯一键 + 状态机（PROCESSING/SUCCESS/FAILED）+ 响应回放 + FAILED 可重试。
- [x] `CheckoutController` 的 `POST /api/checkout/orders` 接收必填 `Idempotency-Key`，缺失返回明确业务错误。
- [x] `user-ui` 下单请求增加 `Idempotency-Key`（每次点击生成 UUID），提交中禁用按钮。

**完成标准**：同键同哈希返回原结果；同键不同哈希拒绝；100 并发只产生 1 个订单；过期清理可执行。
**验证**：`mvn -pl mall-order-service test -Dtest=OrderIdempotencyServiceTest` + `cd user-ui && npm run test:logic`。

## T6 Controller 迁移与网关路由

- [x] 迁入 `CheckoutController`、`OrderInfoController`、`OrderShipmentController`、`AdminOrderShipmentController`、`OrderInternalController`。
- [x] 从 user-bff / admin-bff 删除上述 Controller 及无用 import/注入。
- [x] 网关按 §11.1 新增 order 路由，顺序：退款 → `/api/admin/order/**` → admin-bff → 支付 → order 公共路由 → user-bff。
- [x] payment-service / refund-service 的 `order.service.base-url` 默认值改为 `http://127.0.0.1:8085`。
- [ ] 冒烟：下单、订单列表/详情、取消、确认收货、发货、内部订单查询。
  - 说明：本机无 DM8/Redis/RabbitMQ 运行环境，未执行运行时冒烟；已用全量编译、启动配置与单测/边界测试覆盖，运行时冒烟需在具备中间件的环境补做。

**完成标准**：所有订单对外路径经 8080 命中 order-service；`/api/order/*/cancel` 仍命中 refund-service；`/api/admin/**` 其余路径仍命中 admin-bff。
**验证**：启动 gateway/order/refund/payment 后逐条 curl；`mvn -pl mall-gateway -am -Dmaven.test.skip=true package`。

## T7 MQ 与定时任务归属

- [x] 迁移 `OrderCloseRabbitConfig`（delay/release/failure/parking），Queue arguments 与现状完全一致。
- [x] 迁移 `OrderCloseConsumer`、`PaymentSucceededConsumer`，保持「业务 → 去重回写 → basicAck」顺序与失败外抛。
- [x] 迁移 `TimeoutOrderCloseScheduler`、`MockLogisticsSimulationJob`。
- [x] order-service 开启消费者与调度；user-bff 仅保留 `LocalMessageSendJob`；admin-bff 保持关闭。
- [x] 清理 user-bff / mall-core 中仅被订单使用的配置键（逐个确认引用）。

**完成标准**：order-service 唯一声明并消费订单/支付事件队列；user-bff 不再消费订单队列；队列声明无参数冲突。
**验证**：`OrderCloseRabbitConfigTest`、`OrderCloseConsumerTest`、`PaymentSucceededConsumerTest` 通过；本地启动无 `PRECONDITION_FAILED_QUEUE`。

## T8 mall-core / BFF 残留清理与 schema

- [x] 确认 `mall-core` 不再包含 `cc.ivera.order.**` 与订单 Mapper XML。
- [x] 确认 `mall-core` 无订单测试、无对 `cc.ivera.order` 的 import。
- [x] 按编译结果清理因搬迁产生的 orphan 依赖（保留 bill/shared 仍使用的依赖）。
- [x] 复核 `schema.sql`：两张新表、DROP 守卫、可重复执行。

**完成标准**：`rg "cc\.ivera\.order" backend/mall-core` 无结果；order-service 的依赖树中无 `mall-core`；schema 在空库与存量库执行结果一致。
**验证**：`mvn -pl mall-core -am -Dmaven.test.skip=true compile`；`mvn -pl mall-order-service dependency:tree | Select-String mall-core`（应为空）。

## T9 测试迁移与新增

- [x] 迁移 7 个订单测试类到 order-service，保持原断言。
- [x] 新增 `OrderIdempotencyServiceTest`、`OrderSagaOrchestratorTest`、`OrderSagaRecoverySchedulerTest`、`OrderInternalControllerTest`、`OrderRemoteAdapterTest`、`OrderContextBoundaryTest`。
- [x] 覆盖 §13.3 六条验收用例。

**完成标准**：order-service 测试全绿；`mall-core` 测试数按迁出量减少；ArchUnit 边界测试通过。
**验证**：`mvn -pl mall-order-service test`；`mvn -pl mall-core test`。

## T10 全量回归与文档

- [x] `cd backend && mvn test` 全绿。
- [x] `cd user-ui && npm run test:logic && npm run build` 通过。
- [x] `cd admin-ui && npm run build` 通过。
- [x] 更新 `README.md`、`CODE_INTRO.md`、`AGENTS.md`、`backend/docs/RABBITMQ_OPERATIONS.md`、`microservice_split_plan.md`（P6 完成与偏差）。
- [x] 更新测试基线数字（测试类/用例）与端口/路由清单。
- [x] 回滚步骤复核：停 order-service、撤网关路由、恢复 base-url 后旧制品可运行。

**完成标准**：三套构建与后端全量测试通过；五份文档与代码一致；Definition of Done 全部勾选。
**验证**：按 §13.4 顺序执行并记录结果。
