# P0 契约化单体 · 任务清单

> 规格见 [spec.md](../../spec/p0-contract-monolith/spec.md)。每完成一组执行一次验证，失败即停在当前组修复，不带病继续。
> 实施结果：全部完成，后端 155 个用例全绿（151 既有 + 4 条 ArchUnit 规则）。

## T1 构建依赖

- [x] `backend/pom.xml` 增加 `com.tngtech.archunit:archunit:0.23.1`（test scope）
- [x] 验证：`mvn -q -DskipTests compile`

## T2 ArchUnit 边界守卫

- [x] 新增 `backend/src/test/java/cc/ivera/architecture/ContextBoundaryTest.java`
- [x] R1 禁止跨上下文 `infrastructure`
- [x] R2 禁止跨上下文 `interfaces`
- [x] R3 禁止跨上下文 `domain.repository`
- [x] R4 禁止 `domain` 依赖 Spring / MyBatis / iBatis
- [x] 验证：R1/R4 初始通过；R2/R3 初始失败（作为基线），修复后全部通过

## T3 DTO 收口（修复 R2）

- [x] 新建 `payment/application/dto/`：`AlipayVO`、`PayQueryVO`、`WxPayNativeVO`、`ChannelOrderQueryVO`
- [x] 新建 `refund/application/dto/RefundApplyVO`
- [x] 新建 `cart/application/dto/CartItemVO`
- [x] 删除原 `interfaces/vo/` 下这 5 个文件
- [x] 更新 [spec.md](../../spec/p0-contract-monolith/spec.md) 4.1 列出的全部 import（含 `WxPayController` 的显式 import）
- [x] 验证：`mvn -q -DskipTests compile`；`ContextBoundaryTest` R2 通过

## T4 跨上下文端口（修复 R3）

- [x] 新增 7 个 `cc.ivera.api.*` 接口
- [x] 新增 4 个 `infrastructure/gateway/*InternalApiAdapter`
- [x] 替换 `CheckoutServiceImpl`、`OrderInfoServiceImpl`、`AdminOrderShipmentController`、`CartServiceImpl`、`PaymentOrderServiceImpl`、`RefundOrderServiceImpl`、`ExceptionRefundServiceImpl`、`BillReconcileServiceImpl` 的注入类型
- [x] 同步 3 个测试的 mock 类型
- [x] 验证：`mvn -q -DskipTests compile`；`ContextBoundaryTest` R3 通过

## T5 回归

- [x] `cd backend; mvn test "-DargLine=-Duser.timezone=Asia/Shanghai"`（155 用例全绿）
- [x] 复核跨上下文 import：`infrastructure`/`interfaces`/`domain.repository` 均为 0
- [x] `cd user-ui; npm run test:logic`（1/1 通过）
- [x] 同步文档：`CODE_INTRO.md`（依赖方向 + 测试基线）、`AGENTS.md`、`README.md`（24 类 / 155 用例）
