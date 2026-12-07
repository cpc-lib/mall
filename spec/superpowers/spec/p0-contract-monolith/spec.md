# P0 契约化单体 · 实施规格

> 对应方案：[microservice_split_plan.md](../../plan/microservice-split/plan.md) 第 7 章 P0。
> 本阶段**不改变任何运行时行为**，只做边界守卫与调用收口；不启动网关、不拆物理模块、不动数据库。

## 1. 目标与验收

| 项 | 目标 | 验收方式 |
|---|---|---|
| 边界守卫 | 跨上下文依赖只允许落在 `application` / `domain`，禁止 `infrastructure`、`interfaces`、`domain.repository` | ArchUnit 测试 |
| DTO 收口 | 跨上下文共用的 5 个 VO 从 `interfaces.vo` 迁到提供方 `application.dto` | 编译 + ArchUnit |
| 调用收口 | 跨上下文直接注入仓储改为注入 `cc.ivera.api.*` 端口，进程内实现委托原仓储 | 编译 + 151 个既有用例 |
| 行为不变 | 现有 151 个用例结果与拆分前一致 | `mvn test` |
| 领域纯净 | `domain` 包不依赖 Spring / MyBatis | ArchUnit 测试 |

已知基线问题（不属本次修改）：在 JVM 默认时区为 `America/Los_Angeles` 时，`WxTradeBillParserTest` 有 2 个用例因时区断言失败；使用 `-Duser.timezone=Asia/Shanghai` 运行即为全绿。

## 2. 关键决策

1. **不做物理 Maven 多模块拆分**。P0 只建立包级契约 `cc.ivera.api.*`；`mall-api-*` / `mall-*-service` 物理模块在 P1 引入网关与第一个 BFF 时再落地，避免一次性搬动全部源码造成不可回滚的大 diff。
2. **端口返回既有领域模型**。`Product`、`OrderInfo`、`OrderItem`、`PaymentOrder`、`RefundOrder` 继续作为跨上下文返回类型，符合 `AGENTS.md` 第 4 章“跨上下文可依赖对方 domain 模型”。转 DTO 留给各服务抽取阶段。
3. **只迁移仓储类跨上下文访问**。跨上下文 `application` 接口调用（`OrderInfoService`、`InventoryService`、`CartService`、`ShippingAddressService`、`PaymentSuccessService`、`ExceptionRefundService` 等）本已是接口，不在 P0 改动。
4. **退款额度写权限仍留在 refund**。把 `refund_frozen_amount / refunded_amount` 的权威写者迁到 order 是 P5 的验收项，P0 仅把现有 `OrderRepository` 调用改由端口转发，语义一字不改。
5. **支付配置网关不迁**。`PaymentConfigGateway` 是 `payment.domain.gateway` 端口（非仓储），按 `AGENTS.md` 允许跨上下文依赖，留到 P4 处理。

## 3. 边界规则（ArchUnit）

新增测试：`backend/src/test/java/cc/ivera/architecture/ContextBoundaryTest.java`

- 依赖：`com.tngtech.archunit:archunit:0.23.1`（test scope）。选择该版本的原因：Java 8 字节码、slf4j-api 1.7.30 与 Spring Boot 2.3.7 一致；不使用 `archunit-junit5`，避免与 JUnit 5.6 引擎冲突。
- 扫描范围：`cc.ivera`，`ImportOption.DoNotIncludeTests`。
- 上下文集合：`bill`、`cart`、`order`、`payment`、`product`、`refund`、`user`、`shared`（`shared` 只能被依赖，不能依赖任何上下文）。
- 规则：
  - R1 禁止跨上下文依赖 `cc.ivera.<ctx>.infrastructure..`
  - R2 禁止跨上下文依赖 `cc.ivera.<ctx>.interfaces..`
  - R3 禁止跨上下文依赖 `cc.ivera.<ctx>.domain.repository..`
  - R4 禁止 `cc.ivera.<ctx>.domain..` 依赖 `org.springframework..`、`com.baomidou..`、`org.apache.ibatis..`

实施前实测：R1 当前为 0 违规；R2 有 6 处违规（见 4.1）；R3 有 8 个消费者文件违规（见 4.2）；R4 当前为 0 违规。

## 4. 改动清单

### 4.1 DTO 迁移（消除 R2 违规）

| 原位置 | 新位置 | 调用方需改 import |
|---|---|---|
| `payment.interfaces.vo.AlipayVO` | `payment.application.dto.AlipayVO` | `order.interfaces.CheckoutController` |
| `payment.interfaces.vo.PayQueryVO` | `payment.application.dto.PayQueryVO` | `order.interfaces.CheckoutController` |
| `payment.interfaces.vo.WxPayNativeVO` | `payment.application.dto.WxPayNativeVO` | `order.interfaces.CheckoutController`、`payment.application.impl.wxpay.WxPayOrderService`、`payment.application.wxpay.WxPayOrderFacade`、`payment.interfaces.WxPayController`、`payment.interfaces.WxPayV2Controller` |
| `payment.interfaces.vo.ChannelOrderQueryVO` | `payment.application.dto.ChannelOrderQueryVO` | `order.interfaces.CheckoutController`、`order.interfaces.AdminOrderShipmentController`、`payment.application.AliPayService`、`payment.application.ChannelPaymentQueryDispatcher`、`payment.application.ChannelPaymentQueryHandler`、`payment.application.impl.AliPayServiceImpl`、`payment.application.impl.wxpay.WxChannelPaymentQueryHandler` |
| `refund.interfaces.vo.RefundApplyVO` | `refund.application.dto.RefundApplyVO` | `order.interfaces.OrderShipmentController`、`refund.application.RefundOrderService`、`refund.application.impl.RefundOrderServiceImpl`、`refund.interfaces.AdminRefundOrderController`、`refund.interfaces.RefundApplyController` |
| `cart.interfaces.vo.CartItemVO` | `cart.application.dto.CartItemVO` | `cart.application.CartService`、`cart.application.impl.CartServiceImpl`、`cart.interfaces.CartController`、`order.application.impl.CheckoutServiceImpl`、测试 `CartServiceImplTest` |

约束：类名、字段、JSON 结构完全不变；只改 package 与 import。`WxPayController` 的 `interfaces.vo.*` 通配 import 需为 `WxPayNativeVO` 增加显式 import；`WxPayOrderService` / `WxPayOrderFacade` 仍使用 `WxPayJsapiVO`、`WxPayStatusVO`（不迁移）。

### 4.2 跨上下文端口（消除 R3 违规）

新增 7 个接口：

| 接口 | 方法（与现有仓储方法逐一对齐） |
|---|---|
| `cc.ivera.api.product.ProductQueryApi` | `Product findById(Long)` |
| `cc.ivera.api.order.OrderQueryApi` | `OrderInfo findByOrderNo(String)`、`List<OrderItem> listItemsByOrderNo(String)`、`OrderItem findItemById(Long)` |
| `cc.ivera.api.order.OrderRefundQuotaApi` | `freezeOrderRefund`、`releaseOrderRefundFreeze`、`settleOrderRefund`、`applyOrderRefundStatus`、`freezeItemRefund`、`releaseItemRefundFreeze`、`settleItemRefund`、`casCloseIfFullRefunded`（签名与 `OrderRepository` 一致） |
| `cc.ivera.api.order.OrderStatusCommandApi` | `void markPaying(String orderNo)`（原 `casUnpaidToPaying`）、`void closeOversold(String orderNo)`（原 `updateLegacyStatus(orderNo, OVER_SOLD_CLOSED)`） |
| `cc.ivera.api.payment.PaymentOrderQueryApi` | `findByPaymentNo`、`listByOrderNoAsc`、`listByPaymentNos`、`listByChannelAndOrderNos`、`listByChannelAndChannelOrderNos`、`listSuccessByChannelAndPaidTimeRange`、`findSuccessPaymentOrderForRefund` |
| `cc.ivera.api.payment.PaymentOrderCommandApi` | `closeActiveByOrderNo`、`freezeChannelRefund`、`settleChannelRefund` |
| `cc.ivera.api.refund.RefundLedgerQueryApi` | `listByRefundNos`、`listSuccessBySuccessTimeRange` |

新增 4 个进程内适配器（`@Component`，只委托本上下文仓储）：

- `product.infrastructure.gateway.ProductInternalApiAdapter` → `ProductRepository`
- `order.infrastructure.gateway.OrderInternalApiAdapter` → `OrderRepository`（实现 3 个 order 端口）
- `payment.infrastructure.gateway.PaymentInternalApiAdapter` → `PaymentOrderRepository`（实现 2 个 payment 端口）
- `refund.infrastructure.gateway.RefundInternalApiAdapter` → `RefundOrderRepository`

消费者替换（字段名保持不变，仅类型 / import / 构造参数变化，方法调用行不改）：

| 文件 | 由 | 改为 |
|---|---|---|
| `order.application.impl.CheckoutServiceImpl` | `ProductRepository` | `ProductQueryApi` |
| `order.application.impl.OrderInfoServiceImpl` | `ProductRepository`、`PaymentOrderRepository` | `ProductQueryApi`、`PaymentOrderCommandApi` |
| `order.interfaces.AdminOrderShipmentController` | `PaymentOrderRepository` | `PaymentOrderQueryApi` |
| `cart.application.impl.CartServiceImpl` | `ProductRepository` | `ProductQueryApi` |
| `payment.application.impl.PaymentOrderServiceImpl` | `OrderRepository` | `OrderStatusCommandApi`（`casUnpaidToPaying` → `markPaying`） |
| `refund.application.impl.RefundOrderServiceImpl` | `OrderRepository`、`PaymentOrderRepository` | `OrderQueryApi + OrderRefundQuotaApi`、`PaymentOrderQueryApi + PaymentOrderCommandApi` |
| `refund.application.impl.ExceptionRefundServiceImpl` | `OrderRepository`、`PaymentOrderRepository` | `OrderQueryApi + OrderRefundQuotaApi + OrderStatusCommandApi`、`PaymentOrderQueryApi + PaymentOrderCommandApi` |
| `bill.application.impl.BillReconcileServiceImpl` | `PaymentOrderRepository`、`RefundOrderRepository` | `PaymentOrderQueryApi`、`RefundLedgerQueryApi` |

同步修改 3 个测试的 mock 类型（不改断言）：
`CartServiceImplTest`、`RefundOrderServiceImplTest`、`BillReconcileServiceImplTest`。

### 4.3 构建

`backend/pom.xml` 增加：

```xml
<dependency>
  <groupId>com.tngtech.archunit</groupId>
  <artifactId>archunit</artifactId>
  <version>0.23.1</version>
  <scope>test</scope>
</dependency>
```

## 5. 明确不做

- 不新增 `t_payment_deal`、`t_cart_item`、`t_idempotency`、`t_saga_instance` 等表（P2/P4/P6）。
- 不引入网关、BFF、Spring Cloud、Feign、Nacos（P1）。
- 不改任何 Controller 路由、请求/响应 JSON、MQ 拓扑、状态机与 SQL。
- 不删除 `payment.interfaces.vo` 中未被跨上下文引用的类（`AlipayFormVO`、`DownloadUrlVO`、`PaymentAppViewVO`、`StringResultVO`、`WxPayJsapiVO`、`WxPayStatusVO`）。
- 不处理 `WxTradeBillParserTest` 的时区问题。

## 6. 验证步骤

1. `cd backend; mvn -q -DskipTests compile` → 编译通过。
2. `cd backend; mvn test "-DargLine=-Duser.timezone=Asia/Shanghai"` → 155 个用例（151 既有 + 4 条 ArchUnit 规则）全绿。
3. 复核跨上下文 import 统计：`infrastructure` = 0，`interfaces` = 0，`domain.repository` = 0。
4. `cd user-ui; npm run test:logic` → 前端逻辑测试基线不变（本次未改前端）。

## 7. 风险与回滚

| 风险 | 缓解 |
|---|---|
| 端口方法与仓储签名不一致导致行为变化 | 方法逐一对齐，适配器只做委托，不新增判断 |
| Spring 注入歧义（同一仓储多实现） | 新端口只有 1 个 `@Component` 实现 |
| 错误地把退款写权限迁走 | 明确 P0 不改变写归属，仅在 P5 调整 |
| ArchUnit 版本与 JUnit 5.6 / slf4j 冲突 | 选用 0.23.1，只用 core 包，不引 junit5 引擎 |

回滚：本次改动不涉及数据库、配置与接口契约，直接回退本次提交即可。
