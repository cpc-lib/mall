# P5 实施任务（refund 物理抽取）

> 规格：[spec.md](../../spec/p5-refund-service/spec.md)。按顺序执行；同一文件不得并行修改。
> 每个任务完成后先跑该任务的定向编译/测试，再进入下一个；T8 做全量回归与文档同步。
> 编译/测试前必须设置：`$env:JAVA_HOME='D:\develop\java\jdk25.0.5_0'; $env:Path="$env:JAVA_HOME\bin;$env:Path;"`

## 依赖关系

```text
T1 ──→ T2 ──→ T3 ──→ T4 ──→ T5 ──→ T6 ──→ T7 ──→ T8
```

- T1 先拆模块与契约，保证后续模块可编译。
- T2 建立 order 侧退款内部契约；T3 才能把 refund 实现搬出。
- T5 删除 mall-core 残留并切换 bill 远程读取。
- T7 完成测试迁移与新增测试；T8 全量回归与文档。

---

## T1 模块骨架与 mall-api-refund

**改动**

- `backend/pom.xml`：新增 `<module>mall-api-refund</module>`、`<module>mall-refund-service</module>`，补 `dependencyManagement`。
- 新建 `mall-api-refund/pom.xml`（依赖 `mall-common`、spring-amqp、lombok）。
- 搬迁 spec 4.1：`cc.ivera.api.refund.RefundLedgerQueryApi`、`cc.ivera.refund.domain.model.RefundOrder`、`cc.ivera.refund.infrastructure.config.RefundStatusSyncRabbitConfig`；按编译错误补齐 `RefundOrder` 直接引用的最小类型。
- 新建 `mall-refund-service/pom.xml`（依赖 api-refund / api-order / api-payment / api-product / infra / web / validation / amqp / redis / mybatis-plus / DM 驱动 / springdoc / lombok / test / archunit）。
- `mall-core/pom.xml` 增加 `mall-api-refund` 依赖。

**完成标准**

- [x] 两个新模块被 Maven 识别。
- [x] `mall-api-refund` 编译通过，且不含仓储/PO/Mapper/ServiceImpl/Controller。
- [x] `mall-core`、两个 BFF 编译通过（此时退款实现仍在 mall-core，允许暂时保留同包类，但不得出现同包同名类重复提供）。

**验证**

```powershell
cd backend
mvn -pl mall-api-refund,mall-api-order,mall-api-payment,mall-api-product,mall-infra -am -DskipTests package
mvn -pl mall-core -am -DskipTests compile
```

---

## T2 order 侧退款内部契约

**改动**

- `cc.ivera.api.order.OrderQueryApi`、`OrderRefundQuotaApi` 从 mall-core 迁入 `mall-api-order`（包名不变）。
- 新增 `cc.ivera.api.order.OrderRefundStatusCommandApi`（spec 5.3）。
- `OrderInternalApiAdapter` 实现 `OrderRefundStatusCommandApi`，委托 `OrderInfoService.updateStatusByOrderNo`。
- `OrderInternalController` 增加 spec 5.3 的 14 个端点；只做参数转发，不新增业务逻辑。
- `OrderInfoService` 不新增方法。

**完成标准**

- [x] `mall-api-order` 编译通过。
- [x] mall-core 编译通过，原有 payment 内部端点行为不变。
- [x] 新增端点均校验 `X-Internal-Service-Token`（复用现有 `InternalServiceWebConfig` 配置）。
- [x] 无 `select ... for update`、无业务规则变化。

**验证**

```powershell
cd backend
mvn -pl mall-api-order -am -DskipTests package
mvn -pl mall-core -am -DskipTests compile
```

---

## T3 refund-service 主实现搬迁与远程适配器

**改动**

- 将 mall-core 中 `cc.ivera.refund.**` 除 `RefundLedgerQueryApi`、`RefundOrder`、`RefundStatusSyncRabbitConfig` 外的全部实现迁入 `mall-refund-service`。
- 迁移 `RefundInfoMapper.xml`、`RefundItemMapper.xml`、`RefundOrderMapper.xml` 到 refund-service `resources/mapper/`。
- 新增 `cc.ivera.refundservice.RefundServiceApplication`（`scanBasePackages="cc.ivera"`、`@EnableScheduling`、`@EnableRabbit`）。
- 替换依赖：
  - `OrderInfoService.getOrderByOrderNo` → `OrderQueryApi.findByOrderNo`（`RefundApplicationServiceImpl`、`RefundInfoServiceImpl`、`OrderRefundStatusService`）。
  - `OrderInfoService.updateStatusByOrderNo` → `OrderRefundStatusCommandApi.updateLegacyStatus`（`OrderRefundStatusService`）。
  - `InventoryService` → 新增域端口 `RefundInventoryGateway` + `RefundInventoryRemoteAdapter`（spec 5.4）。
- 新增远程适配器（spec 5.2）：`OrderRefundRemoteAdapter`、`PaymentChannelRefundRemoteAdapter`、`PaymentOrderRemoteAdapter`。
- 新增 `InternalServiceAuthInterceptor` / `InternalServiceWebConfig`、`UserAuthRemoteVerifier`（照搬 payment-service）。
- 新增 `application.yml`（spec 7.1）。

**完成标准**

- [x] `mall-refund-service` 编译通过。
- [x] `cc.ivera.refund` 下无 `cc.ivera.order.application`、`cc.ivera.order.domain.repository`、`cc.ivera.order.infrastructure`、`cc.ivera.product.infrastructure`、`cc.ivera.payment.application.impl` 引用。
- [x] 退款 Mapper XML 已从 mall-core 删除，namespace 保持原包名。
- [x] 退款实现类在 mall-core 中已删除（`RefundLedgerQueryApi`、`RefundOrder`、`RefundStatusSyncRabbitConfig` 除外）。

**验证**

```powershell
cd backend
mvn -pl mall-refund-service -am -DskipTests compile
mvn -pl mall-core -am -DskipTests compile
```

---

## T4 Controller 迁移与内部契约端点

**改动**

- 按 spec 4.4 迁移 6 个 Controller 到 refund-service，路径保持不变。
- 新增 `RefundOrderCancelController`（`POST /api/order/{orderNo}/cancel`），将 `OrderShipmentController` 的 `cancelPaidOrder` 与 `RefundOrderService` 注入删除。
- 新增 `RefundInternalController`（spec 5.1）。

**完成标准**

- [x] user-bff / admin-bff 中不再有退款 Controller。
- [x] `OrderShipmentController` 仅保留物流查询与确认收货，编译通过。
- [x] `RefundInternalController` 只读 `RefundOrderRepository`，不附加业务规则。
- [x] `RefundInternalControllerTest` 通过。

**验证**

```powershell
cd backend
mvn -pl mall-refund-service -am -Dtest=RefundInternalControllerTest test
mvn -pl mall-user-bff,mall-admin-bff -am -DskipTests compile
```

---

## T5 mall-core 远程账本与残留清理

**改动**

- 删除 `cc.ivera.refund.infrastructure.gateway.RefundInternalApiAdapter`。
- 新增 `cc.ivera.refund.infrastructure.remote.RefundLedgerRemoteAdapter implements RefundLedgerQueryApi`，调用 `/internal/refund/ledger`、`/internal/refund/ledger/success`。
- `application-core.yml` 增加 `refund.service.base-url` 与超时配置。
- 清理 mall-core 退款残留（package-info、无引用配置、测试资源）。

**完成标准**

- [x] `BillReconcileServiceImpl` 仅依赖 `RefundLedgerQueryApi`，账账核对逻辑不变。
- [x] mall-core / user-bff / admin-bff 编译通过。
- [x] mall-core 仅保留 `RefundLedgerRemoteAdapter` 一个退款基础设施类。

**验证**

```powershell
cd backend
mvn -pl mall-core,mall-user-bff,mall-admin-bff -am -DskipTests compile
mvn -pl mall-core -am -Dtest=BillReconcileServiceImplTest test
```

---

## T6 网关与配置

**改动**

- `mall-gateway/src/main/resources/application.yml`：新增 spec §2 的 `mall-refund-service` 路由，置于 admin-bff 与 payment 路由之前。
- user-bff / admin-bff 配置：删除仅退款使用的扫描周期配置（如无引用），保留 `payment.refund.status-sync-delay-ms` 所需的拓扑声明默认值。
- 确认 refund-service 的 `payment.refund.status-sync-delay-ms` 与 user-bff 声明值一致（队列参数不可原地修改）。

**完成标准**

- [x] 网关路由顺序满足：refund → admin → payment → user-bff。
- [x] `/api/wx-pay/refunds`、`/api/wx-pay/refunds/notify`、`/api/order/*/cancel` 均命中 refund-service。
- [x] refund-service 启动时 RabbitMQ 队列参数无 `PRECONDITION_FAILED`。

**验证**

```powershell
cd backend
mvn -pl mall-gateway -am -DskipTests package
```

---

## T7 测试迁移与新增

**改动**

- 迁移 spec 9.1 的 9 个测试类到 `mall-refund-service/src/test/java`。
- 新增 spec 9.2 的 6 个测试类。
- 删除 mall-core 中已迁移的退款测试，修正受影响的父测试引用。

**完成标准**

- [x] 9 个迁移测试在 refund-service 通过。
- [x] 新增测试覆盖远程适配器、内部端点、上下文边界。
- [x] `RefundContextBoundaryTest` 拦截跨上下文实现引用。
- [x] 全量 `mvn test` 通过。

**验证**

```powershell
cd backend
mvn -pl mall-refund-service -am test
mvn test
```

---

## T8 全量回归与文档

**改动**

- 运行 spec 9.3 全部回归命令。
- 同步 `README.md`、`CODE_INTRO.md`、`AGENTS.md`、`backend/docs/RABBITMQ_OPERATIONS.md`、`spec/superpowers/plan/microservice-split/plan.md`（P5 实施状态）。
- 按实际结果更新测试基线数字。

**完成标准**

- [x] `mvn test` 全量通过。
- [x] `user-ui` 的 `npm run test:logic`、`npm run build` 通过。
- [x] `admin-ui` 的 `npm run build` 通过。
- [x] 文档中的模块、端口、路由、后台任务归属与代码一致。
- [x] 无无关改动与无关格式化。

**验证**

```powershell
cd backend
mvn test

cd ../user-ui
npm run test:logic
npm run build

cd ../admin-ui
npm run build
```
