# P7 bill-service 任务清单

> 每完成一项即勾选对应复选框，并在提交前执行该项「验证」。全部完成后跑 §8.3 全量回归。
> 规格见 [spec.md](../../spec/p7-bill-service/spec.md)。

## T1 模块骨架与运行配置

- [x] 在 `backend/pom.xml` 的 `<modules>` 注册 `mall-bill-service`（放在 `mall-order-service` 之后）。
- [x] 新建 `backend/mall-bill-service/pom.xml`：依赖 `mall-common`、`mall-api-payment`、`mall-api-refund`、`mall-infra`、web、validation、data-redis、MyBatis-Plus、DM8 驱动、springdoc、lombok、POI 5.2.5 + commons-compress 1.26.1、测试依赖（含 ArchUnit）；**不依赖 `mall-core`**。
- [x] 新建 `cc.ivera.billservice.BillServiceApplication`（`scanBasePackages=cc.ivera`，不开启 Scheduling/Rabbit）。
- [x] 新建 `application.yml`：8088、DM8、Redis、mapper-locations、`internal.service.token`、payment/refund/user base-url、`spring.rabbitmq.listener.simple.auto-startup=false`、`local-message.relay-enabled=false`。
- [x] 新增 `cc.ivera.bill.security.UserAuthRemoteVerifier`（复用 order-service 同款实现）。

**完成标准**：模块可编译；启动类无缺失 Bean（静态检查）；bill-service 不暴露 `/internal/**`，`/api/reconciliation/**` 由 mall-common 的 `AuthInterceptor` 校验登录与 `ROLE_ADMIN`。
**验证**：`mvn -pl mall-bill-service -am -Dmaven.test.skip=true package` 通过。

## T2 账单领域与持久化搬迁

- [x] 将 `mall-core` 的 `cc.ivera.bill.application/domain/infrastructure`（41 个 Java 文件）迁入 bill-service。
- [x] 迁移 `BillImportMapper.xml`、`BillRecordMapper.xml`、`BillReconcileDiscrepancyMapper.xml`，核对 namespace。
- [x] 删除 `mall-core` 中已迁出的账单源码与 XML。
- [x] 确认 `cc.ivera.bill.domain` 无 Spring / MyBatis-Plus / infrastructure 引用（ArchUnit 守卫）。

**完成标准**：bill-service 编译通过；3 个 XML 可被 `classpath:mapper/*.xml` 扫描。
**验证**：`mvn -pl mall-bill-service -am -Dmaven.test.skip=true compile` 通过。

## T3 Controller 与远程适配器

- [x] 将 `ReconciliationController` 从 `mall-admin-bff` 迁入 `cc.ivera.bill.interfaces`，路径与方法签名不变。
- [x] 从 admin-bff 删除该 Controller，确认无残留 import。
- [x] 新增 `cc.ivera.bill.infrastructure.remote.PaymentLedgerRemoteAdapter`（实现 `PaymentOrderQueryApi`，指向 `/internal/payment/orders`）。
- [x] 将 `RefundLedgerRemoteAdapter` 从 mall-core 迁入 `cc.ivera.bill.infrastructure.remote`，逻辑不变。
- [x] 删除 mall-core 的 `RefundLedgerRemoteAdapter`。
- [x] 删除 mall-core `pom.xml` 的 POI 与 commons-compress 依赖。

**完成标准**：账单域只依赖 `PaymentOrderQueryApi` / `RefundLedgerQueryApi` 接口；无 `cc.ivera.payment/refund.infrastructure` 直接引用。
**验证**：`mvn -pl mall-bill-service,mall-core,mall-admin-bff -am -Dmaven.test.skip=true compile` 通过。

## T4 网关路由与配置清理

- [x] 网关新增 `mall-bill-service` 路由：`Path=/api/reconciliation/**` → 8088，置于 admin-bff 路由之前。
- [x] 从 admin-bff 路由的 `Path` 中移除 `/api/reconciliation/**`。
- [x] 复核 mall-core `application-core.yml` 的 `refund.service.*`：无引用，已删除。
- [x] 复核 mall-core 中 `PaymentOrderRemoteAdapter` 等其它适配器仍被 BFF 使用，不做删除。

**完成标准**：路由顺序为 退款 → admin order → bill → admin-bff → payment → order → user-bff。
**验证**：`mvn -pl mall-gateway -am -Dmaven.test.skip=true package` 通过。

## T5 测试迁移与新增

- [x] 迁移 `BillReconcileServiceImplTest`、`WxTradeBillParserTest`、`BillPOConvertersTest`、`RefundLedgerRemoteAdapterTest`，断言保持不变。
- [x] 新增 `BillContextBoundaryTest`（ArchUnit 边界守卫）。
- [x] 新增 `PaymentLedgerRemoteAdapterTest`（5 条查询路径、请求体、错误映射）。
- [x] 确认 `mall-core` 测试数量按迁出量减少，`ContextBoundaryTest` 更新后仍通过。

**完成标准**：bill-service 测试 34/34 全绿；迁移测试用例数与断言未变。
**验证**：`mvn -pl mall-bill-service -am test` 通过（6 个测试类 / 34 个用例）；`mvn -pl mall-core -am clean test` 通过（5 个测试类 / 28 个用例）。

## T6 全量回归与文档

- [x] `cd backend && mvn test` 全绿（65 个测试类 / 323 个用例）。
- [x] `cd user-ui && npm run test:logic && npm run build` 通过。
- [x] `cd admin-ui && npm run build` 通过。
- [x] 更新 `README.md`、`backend/README.md`、`CODE_INTRO.md`、`AGENTS.md`、`microservice_split_plan.md`。
- [x] 更新测试基线（测试类/用例）与端口/路由清单。
- [x] 记录运行时冒烟状态：本机无 DM8/Redis/RabbitMQ 运行环境，上传/汇总/差异处理冒烟待有中间件环境补做；静态契约由迁移测试与新增适配器测试覆盖。

**完成标准**：三套构建与后端全量测试通过；文档与代码一致；Definition of Done 全部勾选。
**验证**：按 spec §8.3 顺序执行并记录结果。

## T7 回滚复核

- [x] 确认回滚只需停 8088、还原网关路由与旧制品，无 DB 变更。
- [x] 在文档中写明回滚步骤（spec §10）。

**完成标准**：回滚步骤可执行且无数据迁移。
**验证**：核对网关配置差异与 `schema.sql` 未变更。
