# Backend DDD 限界上下文改造实施计划

## 一、Repository Research（现状研究结论）

- 后端为 Spring Boot 2.3.7 / Java 8 / MyBatis-Plus，包名根 `cc.ivera`，当前按**技术分层**分包：
  `controller(25)` / `service + service.impl(30+)` / `entity(20，MyBatis-Plus 注解实体，PO 即领域对象)` /
  `mapper(19 接口 + resources/mapper 下 18 个 XML)` / `dto` / `vo` / `enums` / `mq` / `job` / `config` /
  `security` / `lock` / `storage` / `event` / `handler` / `util` / `domain.refund.RefundPolicy`(仅此一个 domain 类)。
- 扫描配置：`Application` 在 `cc.ivera`（`@SpringBootApplication` 全包扫描，子包任意迁移均生效）；
  `MyBatisPlusConfig` 上 `@MapperScan("cc.ivera.mapper")`；`application.yml` 中 `mapper-locations: classpath:mapper/*.xml`。
- 18 个 XML 内 `namespace=` 引用 Mapper 接口全限定名，`resultType/parameterType` 引用实体全限定名——**迁移时必须同步改写**。
- Controller 存在跨层注入：如 `CheckoutController` 直接注入 `AliPayService`、`WxPayOrderFacade`（渠道基础设施）。
- Service 内大量 `LambdaQueryWrapper`（PO 方法引用）+ Mapper 直调；领域服务（RefundPolicy、OrderRefundStatusService）与基础设施混放。
- 后端 `src/test` 为空；AGENTS.md 要求重构前补特征测试，且测试禁止连真实 DM8/Redis/RabbitMQ。

## 二、目标架构（约束：对外 REST API 不变、业务逻辑一行不改）

### 2.1 包结构：限界上下文 + 上下文内四层

```
cc.ivera
├── shared/                         # 共享内核
│   ├── domain/         (BizException/ErrorCode/OversoldException、跨域共享枚举、端口接口)
│   ├── infrastructure/ (lock 实现、mq outbox(LocalMessage*)、util、config)
│   ├── security/       (AuthContext/AuthPrincipal/AuthInterceptor/JwtTokenService/LoginGuardService/PasswordHasher)
│   └── web/            (R、PageVO、GlobalExceptionHandler)
├── product/  order/  payment/  refund/  user/  cart/  bill/     # 7 个限界上下文
│   └── 每个上下文内：
│       ├── interfaces/       # controller + dto(请求) + vo(响应)
│       ├── application/      # 应用服务(接口+impl)、事件监听器、MQ 消费编排
│       ├── domain/
│       │   ├── model/        # 纯领域实体(POJO，无 MyBatis-Plus 注解)
│       │   ├── enums/        # 本域枚举
│       │   ├── event/        # 领域事件
│       │   ├── gateway/      # 出站端口(渠道/物流等外部能力接口)
│       │   └── repository/   # 仓储接口(签名用领域实体)
│       └── infrastructure/
│           ├── persistence/  # po(MP 注解实体, XxxPO) + mapper(MP 接口) + repository/impl(仓储实现) + converter(PO↔domain)
│           ├── mq/ job/ channel/ logistics/ storage/ parser/  # 按域需要
└── Application.java            # 不动（扫描根）
```

### 2.2 分层依赖规则（批后用 grep 校验）

- `interfaces → application`；**Controller 只注入应用服务**（渠道 Facade 不得出现在 Controller）。
- `application → domain`（本域）；跨上下文只允许依赖**他域 application 服务或 domain 端口/仓储接口**，禁止依赖他域 infrastructure。
- `domain →` 仅 JDK + `shared.domain`；无 Spring/MP/渠道 SDK 依赖。
- `infrastructure → domain`（实现端口/仓储接口），内含 Mapper、PO、LambdaQueryWrapper、渠道 SDK、MQ、定时任务。
- `shared.domain` 无任何依赖；`shared.infrastructure` 实现 shared.domain 端口。

### 2.3 PO / 领域实体 / Repository 粒度规范（核心）

**① 聚合划分：仓储按聚合根设置，不按 Mapper/表一一对应**

一个聚合根一个 Repository 接口（`domain.repository`）；聚合内子对象不单独设仓储，经聚合根装载/持久化；
RepositoryImpl 可注入多个 Mapper 完成聚合装配。各域聚合：

| 上下文 | 聚合根（=仓储数） | 聚合内子对象 | 说明 |
|---|---|---|---|
| product | Product（商品+四桶库存）、StockImport（导入批次） | InventoryTransaction 库存流水、InventoryReservation 预占记录 | 流水/预占写入经库存仓储；二者各设**记录型仓储端口**（追加/释放/分页查询，无独立生命周期管理），不视为按表设仓储反模式 |
| order | Order（OrderInfo+OrderItem）、OrderShipment（履约单） | OrderItem 随 Order 装载 | 两聚合各自独立状态机 |
| payment | PaymentOrder（支付尝试单，成交唯一性核心）、PaymentInfo（支付凭证）、PaymentApp、PaymentChannel | —— | PaymentInfo 与 PaymentOrder 的归属在批次 3 读表结构后确认（同聚合同仓储） |
| refund | RefundApply（RefundInfo+RefundItem）、RefundOrder（渠道退款单） | RefundItem 随申请单装载 | 申请域与渠道退款单两聚合 |
| user | UserAccount、PasswordResetRequest、ShippingAddress、Region | —— | Region 为只读引用数据，仓储仅查询方法 |
| cart | Cart（Redis 购物车） | —— | domain 定义 Cart 仓储端口，infra Redis 实现 |
| bill | BillImport（账单导入，含 BillRecord 流水）、BillDiscrepancy（差异单） | BillRecord 随导入批次查询，不单独设仓储 | 差异单有独立处理状态机 |
| shared | **不设业务仓储** | —— | LocalMessage（outbox 表）是基础设施机制而非业务概念：PO+Mapper+发送服务全部留在 shared.infrastructure.mq，**不拆 domain、不设 Repository**，应用层经 `LocalMessageService` 端口发消息 |

除 LocalMessage 外，所有业务实体均拆分 domain/PO（含配置/引用表：PaymentApp/PaymentChannel/Region——平铺表转换机械，规则统一优于制造特例）。

**② PO ↔ domain 拆分**

- 领域实体：现有 `entity/*` 去掉 `@TableName/@TableField/@TableId/@Version` 等 MP 注解，保留 lombok 与字段/getter，迁入 `<ctx>.domain.model`，**类名保持不变**（如 `OrderInfo`）。
- PO：MP 注解实体迁入 `<ctx>.infrastructure.persistence.po`，类名加 `PO` 后缀（如 `OrderInfoPO`），表名/字段注解原样保留；Mapper 仍一表一个、面向 PO。
- Converter：`<ctx>.infrastructure.persistence.converter.XxxPOConverter`，静态 `toPO / toDomain`（聚合转换含子对象列表），字段同名手写映射（编译期可查字段），不引新依赖；转换只发生在 RepositoryImpl 边界。

**③ Repository 方法粒度（防膨胀）**

- 写操作按用例命名（如 `reserveStock(...)` CAS 根闸门、`save(order)`）；现有 Service 中的 LambdaQueryWrapper 代码整体搬入 RepositoryImpl，**条件一行不改**。
- 读查询不为每个字段组合建方法：后台分页/多条件列表用粗粒度方法（如 `pageRefundApplies(query)`），条件参数沿用现有调用形态。
- 仓储接口签名只用领域实体与基本类型；事务、分布式锁、业务判断、状态推进留在 application/domain，行为不变。
- Mapper 接口统一加 `@Mapper`；`@MapperScan` 改为 `basePackages = "cc.ivera", annotationClass = Mapper.class`（一次改好，后续批次无需再动）。
- XML 文件留在 `resources/mapper/`（mapper-locations 不变），每批同步改写 `namespace/resultType/parameterType` 全限定名。

### 2.4 领域建模深度规范（充血模型，本轮新增重点）

分层归位之外，业务规则从贫血 Service **等价搬入**聚合根/值对象/领域服务。铁律：**逻辑只搬不改**——同样的条件分支、同样的异常类型与消息文案、同样的状态值与赋值顺序；不合并分支、不调整判断顺序、不"顺手修正"坏味道；搬移点在计划/提交说明中逐方法列明。

**① 值对象（shared.domain.model）**

- `Money`：金额（单位：分，long），封装 `plus/minus/isGreaterThanOrEqual/negate` 等运算与非负守卫。
  使用范围：核心聚合（Order/RefundApply/RefundOrder/PaymentOrder）内的金额字段与计算（如退款金额校验、差价核算）；PO 列仍为 Long，Converter 边界完成 Money↔Long；
  **不**全仓替换——VO/DTO/前端契约仍用 long 分，非核心域（cart/bill 展示）保持基本类型。
- 收货地址在 ShippingAddress 聚合内保持实体内字段（不强行抽 Address 值对象，避免无收益样板）。

**② 充血聚合根行为清单（行为宿主从 Service 移入聚合，编排仍留 application）**

| 聚合根 | 搬入的行为（方法名按现状语义，守卫与异常消息等价保留） |
|---|---|
| Product（库存四桶） | `reserve/commit/release/confirmSold/writeOffLost/restock/adjust(qty)`：四桶增减 + **不变量自检**（变动后 available+locked+sold+lost 守恒、扣减桶余额不足抛异常）。注意：防超卖根闸门仍是 Repository 内 `reserveStock` 条件 UPDATE（SQL 不动），聚合方法负责内存变更与前置守卫 |
| Order（OrderInfo+OrderItem） | 状态推进：支付成功标记、关单、履约状态推进、退款状态联动（各当前状态守卫分支与 `BizException` 消息原样搬入）；`OrderItem` 随聚合装载；金额快照合计在聚合工厂内完成 |
| OrderShipment | `ship/startTransit/deliver/confirmReceived`：物流状态机（SHIPPED→IN_TRANSIT→DELIVERED→RECEIVED），**确认收货仅 DELIVERED 可执行**的守卫原样搬入 |
| PaymentOrder | 支付尝试单创建、`markSuccess/close` 状态推进与守卫；"仅一笔 SUCCESS 成交"的判定在 PaymentSuccessService 领域服务编排，聚合提供状态推进 |
| RefundApply（RefundInfo+RefundItem） | `submit/approve/reject/cancel/markRefunding/markSuccess/markFailed`：审批状态机守卫与分支消息原样搬入；冻结额度占用/释放的**计算**经 RefundPolicy 领域服务 + Money，**CAS/行锁留 Repository** |
| RefundOrder | 渠道退款状态同步推进（V1_TO_V2 状态映射现状逻辑搬入聚合/领域服务） |
| StockImport | `confirm()`：PENDING→CONFIRMED 状态守卫（CAS 抢占留 Repository） |
| BillDiscrepancy | `resolve()`：OPEN→已处理 推进与守卫 |
| UserAccount | `enable/disable`、密码校验委托 `PasswordEncoder` 端口（domain 定义端口，infra 复用现有 PasswordHasher 实现） |
| PasswordResetRequest | `handle/reject` 状态推进与守卫 |
| ShippingAddress | `markDefault` 等聚合内行为 |
| Cart | 批次 6 按 Redis 现状结构决定：购物车行为（改量/勾选/移除）搬入 Cart 聚合，Redis 管道操作留 infra |

**③ 其他战术元素归位（不新增重型机制）**

- 领域服务：现有 `RefundPolicy`、`OrderRefundStatusService`、`PaymentSuccessService`（成交唯一性编排）、库存恒等式校验归各域 `domain.service`；方法体逐行搬运。
- 工厂：复杂创建用聚合根静态方法（如 `Order.create(...)`、`RefundSubmit...`），不单独建 Factory 类。
- 领域事件：现有 `RefundSucceededEvent`/`RefundQuotaReleasedEvent` 归 `refund.domain.event`，发布点在聚合/应用服务，Listener 归订阅方 application；**不**引入事件总线中间件。
- 跨上下文：仍走他域应用服务/端口直调（见 2.2），不新建 ACL 框架类。

**④ 搬移边界（什么不进聚合）**

- SQL 条件 UPDATE（CAS 根闸门）、`select for update` 行锁、Redisson 分布式锁、`@Transactional` 边界、MQ 发送、渠道 HTTP 调用：留在 Repository/application/infra。
- 聚合方法只做：内存状态变更、前置状态守卫、不变量自检、值对象运算。

### 2.5 限界上下文与文件归属

| 上下文 | controller | application 服务 | domain.model | enums / 其他 |
|---|---|---|---|---|
| product 商品库存 | AdminProductController、ProductController、StockAdminController | ProductService、ProductStockService、InventoryService、StockImportService | Product、InventoryTransaction、InventoryReservation、StockImport | InventoryBizType；infrastructure: storage/(4 类+StorageConfig/Properties) |
| order 订单履约 | CheckoutController、OrderInfoController、OrderShipmentController、AdminOrderShipmentController | CheckoutService、OrderInfoService、ShipmentService、OrderCloseMessageService | OrderInfo、OrderItem、OrderShipment | OrderStatus、OrderLifecycleStatus、ShipmentStatus；gateway: LogisticsPort；infra: logistics/Mock、mq/OrderClose*、job/TimeoutOrderCloseScheduler、MockLogisticsSimulationJob |
| payment 支付渠道 | WxPayController、WxPayV2Controller、AliPayController、PaymentAppController、PaymentChannelController、PaymentConfigController、support/WxPayNotifyHandler | PaymentInfoService、PaymentOrderService、PaymentSuccessService、PaymentAppService、PaymentChannelService、AliPayService、ChannelPaymentQueryDispatcher、ChannelOrderStatusDispatcher、ExceptionRefundService、PaymentConfigLoader、PaymentAppConfig | PaymentInfo、PaymentOrder、PaymentApp、PaymentChannel | PayType、PaymentOrderStatus、alipay/*、wxpay/*；gateway: 微信/支付宝渠道端口、ChannelPaymentQueryHandler；infra: channel/wxpay(facade3+impl5)、channel/alipay |
| refund 退款 | RefundApplicationController、RefundApplyController、RefundInfoController、AdminRefundOrderController | RefundInfoService、RefundOrderService、RefundApplicationService、RefundStatusSyncMessageService、OrderRefundStatusService | RefundInfo、RefundItem、RefundOrder | RefundPolicy、RefundStatus、RefundApprovalStatus、RefundOrderStatus、RefundType；event/2 事件(监听器按订阅方归属)；infra: mq/RefundStatusSync*、job/RefundStatusSyncScheduler |
| user 用户认证 | AuthController、AdminUserController、AdminPasswordResetRequestController、UserAddressController、RegionController | AuthService、PasswordResetRequestService、ShippingAddressService | UserAccount、PasswordResetRequest、ShippingAddress、Region | infrastructure: persistence（UserAccount 含 XML） |
| cart 购物车 | CartController | CartService | （无持久实体，Redis 数据在 infra） | dto/cart、vo/CartItemVO |
| bill 对账 | ReconciliationController | BillReconcileService | BillImport、BillRecord、BillReconcileDiscrepancy | bill/* 6 枚举；infra: parser/WxTradeBillParser、ParsedBill |
| shared 共享内核 | web: R、PageVO、GlobalExceptionHandler | — | — | domain: BizException、ErrorCode、OversoldException、CommonStatus 及被 2+ 域共用的枚举(PayStatus、FulfillmentStatus、OrderRefundStatus 等，批迁移时按实际引用确定)；security/6 类；infrastructure: lock/(端口+Redisson 实现)、mq/(LocalMessage 全套+RabbitReliabilityConfig)、util/6 工具类、config/(MyBatisPlus、Redisson、Swagger、WebMvcAuth) |

跨域归属要点：
- `ChannelOrderStatusDispatcher` / `ChannelPaymentQueryDispatcher`：支付域（关单/查单通过 payment 应用服务调用）。
- `WxPayBillFacade`：payment 渠道端口实现；`WxTradeBillParser`：bill 基础设施。
- `OrderCloseRabbitConfig`→order.infrastructure.mq；`RefundStatusSyncRabbitConfig`→refund.infrastructure.mq；`RabbitReliabilityConfig`→shared.infrastructure.mq。
- `TimeoutOrderCloseScheduler`、`MockLogisticsSimulationJob`→order.infrastructure.job；`RefundStatusSyncScheduler`→refund.infrastructure.job；`LocalMessageSendJob`→shared.infrastructure。
- vo 归属随主服务：AlipayVO/WxPay*/PayQueryVO/ChannelOrderQueryVO→payment；OrderDetailVO/OrderListVO/Shipment*/→order；Refund*/→refund；LoginVO/UserVO/PasswordResetHandleVO→user；Product*/Inventory*/StockImport*/BatchAdjust*/DownloadUrlVO→product；bill/*→bill；CartItemVO→cart；StringResultVO 按引用归 user（或 shared，批中定）。
- dto 随其 Controller 归属到对应上下文 `interfaces.dto`。

## 三、实施步骤（按域分批，每批独立编译门禁）

每批固定动作：① `git mv` 移动文件（保留历史）→ ② 改 moved 文件 `package` 声明 → ③ 全仓改写 import/引用（Java + XML FQN + yml 无涉）→ ④ 按 2.3 聚合表拆 domain/model(聚合根+子对象) 与 infrastructure/po(XxxPO)、新增 converter（聚合转换含子对象列表，Money↔Long 在边界映射）→ ⑤ **按聚合根**新增 domain.repository 接口 + infra RepositoryImpl（可注入多 Mapper 装配聚合），把 Service 内 wrapper/mapper 调用整段搬入 → ⑥ **按 2.4 行为清单做充血搬移**：状态推进/守卫/不变量/值对象运算从 Service 方法体等价搬入聚合根与领域服务，application 仅留编排（锁、事务、仓储/渠道调用）；搬一个方法编译核对一次 → ⑦ Service/Controller 改注仓储与应用服务 → ⑧ 该批 Converter + 聚合状态机纯单元测试 → ⑨ `mvn -q clean compile -DskipTests` + grep 旧包名零残留。

- **批次 0｜shared 共享内核**：R/PageVO/exception/handler→shared.web、shared.domain；security→shared.security；lock 端口入 shared.domain.lock、Redisson 实现入 shared.infrastructure.lock；util→shared.infrastructure.util；config（MyBatis 含 @MapperScan 改造、Redisson、Swagger、WebMvcAuth）→shared.infrastructure.config；LocalMessage 全套（entity 直接作 PO 留 infra、mapper/service/job/bizType/RabbitReliabilityConfig）→shared.infrastructure.mq，**不拆 domain、不设 Repository**。编译门禁。
- **批次 1｜product**：4 实体拆分 + 仓储/转换器；storage 迁入；3 个 Controller 只注应用服务。编译 + Converter 测试。
- **批次 2｜order**：3 实体拆分；logistics 端口+Mock 实现；OrderClose MQ/2 个 job；CheckoutController 中 alipay/wxpay 下单改为调 payment 应用服务（薄委托，无逻辑变更；若 payment 批次未到，先保留跨层注入并在批次 3 收口）。
- **批次 3｜payment**：4 实体拆分；微信/支付宝渠道端口 + 现有 facade/impl 实现；WxPayNotifyHandler 归 interfaces.support；收口 Controller 跨层注入；PaymentConfigLoader/AppConfig 入 infra。
- **批次 4｜refund**：3 实体拆分；RefundPolicy/事件归 domain；MQ 消费/同步 job 归 infra；监听器按订阅方归属。
- **批次 5｜user**：4 实体拆分（UserAccount 含 XML）；认证/重置密码/地址/区域服务归位。
- **批次 6｜cart**：CartService/Controller/dto/vo 归位（Redis 访问若有则入 infra）。
- **批次 7｜bill**：3 实体拆分；parser 入 infra。
- **收尾**：全仓 grep 校验依赖方向（无 `infrastructure` 被 controller/他域引用、domain 包无 org.springframework/com.baomidou import）；`mvn clean compile`；跑全部 Converter 测试；更新 `CODE_INTRO.md` 架构章节（包结构/分层图）。

## 四、Dependencies and Considerations

- 对外 REST：URL、请求/响应 JSON、状态码、文案全部不变；Controller 方法签名与 `R<>` 包装保持，仅包名与内部注入变化。
- 业务逻辑不变：wrapper 条件、CAS 更新、锁、事务边界、幂等检查、状态机判断逐行搬移，不合并、不"顺手优化"。
- Mapper XML：18 个文件 namespace/resultType/parameterType 随批改写；`resources/mapper/` 目录不动。
- MyBatis-Plus：`@MapperScan` 一次改为 `annotationClass = Mapper.class` 全仓扫描；所有 Mapper 接口补 `@Mapper`。
- 不新增 Maven 依赖；Converter 手写（字段同名，编译期校验）。
- 分支：按 AGENTS.md 命名规范使用 `refactor/ddd-context-restructure`（提交动作另行请示，不在本计划内自动执行）。

## 五、Validation

- 每批：`mvn -q clean compile -DskipTests`（backend/）退出码 0；`grep -r "cc.ivera.<旧包>" src` 零残留；XML FQN grep 核对。
- 每批新增纯 JUnit 单测（不触 DB/Redis/MQ），`mvn test` 通过：
  - Converter：toPO↔toDomain 全字段（含聚合子对象列表、Money↔Long）；
  - **充血聚合状态机**：合法流转通过、非法流转抛 `BizException`（消息与现状一致）、库存四桶变动后守恒、Money 运算边界——作为行为等价搬移的特征锚点。
- 收尾：依赖方向 grep 规则（domain 包禁止 spring/baomidou import；controller 包禁止 mapper/infrastructure import）；人工 Read 抽查每批关键文件（防子代理状态漂移）。
- 说明：`mvn compile` 不启动 Spring 容器，Bean 装配/Mapper 绑定需集成环境（DM8/Redis/RabbitMQ）启动验证——此项列为交付后人工验证项，计划内以静态扫描（@Mapper/@MapperScan/XML namespace 一致性）兜底。

## 六、Risks

- **大批量 import/FQN 改写遗漏**：每批编译门禁 + 旧包名 grep；XML 单独 grep（编译期不可见）。
- **PO↔domain 字段映射漂移**：字段同名 + Converter 单测全字段断言。
- **跨层/跨域依赖方向违规**：每批 grep 依赖规则；Controller 注入点逐个核对。
- **范围蔓延（顺手改逻辑）**：严格执行"只搬不改"；发现疑似坏味道仅记录，不修复。
- **充血搬移等价性漂移**：状态守卫/异常消息/赋值顺序在搬入聚合根时可能走样——逐方法搬移、搬一个编译核对一次，聚合状态机单测锁定合法/非法流转与异常消息；Service 搬空后的编排路径与原调用顺序逐一比对。
- **并行子代理产出漂移/重复抽象**：端口全局先 grep 后新增；子代理产出必须 Read 核对关键特征（package、注入、注解）。
- **Spring 装配问题编译期不可见**：@MapperScan/@Mapper/XML namespace 三项一致性清单逐项核对，收尾提供集成启动验证说明。
