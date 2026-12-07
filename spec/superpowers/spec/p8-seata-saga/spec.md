# P8 下单链路迁移到 Seata Saga 模式规格

> 阶段目标：用 Apache Seata 2.6.0 的 **Saga 模式**（状态机引擎 + TC 持久化实例）替换 order-service 现有的自研 Saga 编排（`OrderSagaOrchestrator` + `t_saga_instance` + 恢复调度），下单业务结果与库存不变量保持不变。
>
> 依据：[AGENTS.md](../../../../AGENTS.md) 第 2、4、5.1、6、7、9、11 节；[P6 order-service 规格](../p6-order-service/spec.md)。

## 1. 目标

1. 下单链路改由 Seata `StateMachineEngine` 驱动，状态机实例、状态明细、定义持久化到 DM8 的 Seata 三张表。
2. 删除自研 Saga 编排与 `t_saga_instance`（含恢复调度中的 Saga 部分），不再维护第二套编排。
3. 保留现有业务语义：库存四桶、`biz_no` 幂等、请求幂等（`Idempotency-Key` + `t_order_request`）、延迟关单 Outbox、失败时不得留下可支付订单。
4. Seata 版本统一为 `org.apache.seata` 2.6.0（`io.seata` 的 2.0.0 starter 不使用）。
5. 文档同步 `CODE_INTRO.md` / `README.md`。

## 2. 非目标与范围决策（需确认）

### 2.1 纳入本次

- 下单（`POST /api/checkout/orders`）的同步编排。

### 2.2 明确不纳入：退款与关单

用户此前答复范围含「下单 + 退款 + 关单」。本文档给出不迁移的技术结论，请确认：

| 链路 | 为何不适合 Seata Saga |
|---|---|
| 退款 | 退款由用户请求 + MQ 事件共同驱动，核心收敛手段是 `t_consumer_dedupe` 去重、MANUAL ACK + Spring Retry + Failure DLQ，以及 `RefundStatusSyncScheduler` 查询渠道后的状态回写。渠道退款**不可逆**，Saga 补偿无法撤销已成功的渠道退款；现有「查渠道再收敛」比 Saga 补偿更正确。 |
| 关单 | 关单是单聚合本地状态推进（订单 CAS + 释放预占，二者都已幂等），入口是延迟 MQ + `TimeoutOrderCloseScheduler` 兜底，没有跨服务的请求级事务。接入 Saga 只会给后台路径额外引入 TC 依赖。 |

如仍要求退款/关单接入，需要单独立项，且必须先解决「渠道退款不可补偿」的语义问题，本文档不覆盖。

### 2.3 其他非目标

- 不改订单状态机取值、单号规则、网关路由、前端页面。
- 不改 `RefundPolicy`、支付成交唯一性、账单核对口径。
- 不做生产级 Seata TC 高可用部署（本地验证用 Docker + file 模式）。
- 不引入 AT 模式（`seata.enable-auto-data-source-proxy=false`），不建 `undo_log`。

## 3. 现状与差距

| 项 | 现状 | 目标 |
|---|---|---|
| 编排 | `OrderSagaOrchestrator` 手写 start/succeed/fail；`OrderSagaService` 用 `REQUIRES_NEW` 写 `t_saga_instance` | Seata `StateMachineEngine.start("order-checkout", ...)` |
| 实例持久化 | 自建 `t_saga_instance` | `seata_state_machine_def` / `seata_state_machine_inst` / `seata_state_inst` |
| 补偿 | 落单事务失败时 `afterRollback` 释放预占；进程中断由 `OrderSagaRecoveryScheduler` 扫描收敛 | 状态机 `CompensateState` 反向补偿；卡住实例由 Seata 控制台（7091）人工重试/终止 |
| 事务边界 | 落单 + 库存预占 + Outbox + 清购物车同一本地事务 | 拆为「本地落单事务 → 远程预占 → 远程清购物车」三个 Saga 步骤 |
| 依赖 | 无 Seata | `org.apache.seata:seata-spring-boot-starter:2.6.0` + 本地/环境的 Seata TC |

## 4. 目标架构

```text
mall-user-bff / gateway
        │ POST /api/checkout/orders
mall-order-service :8085
        │ CheckoutServiceImpl
        │   └─ CheckoutSagaService ── StateMachineEngine.start("order-checkout")
        │            │                        │
        │            │                        └── Seata TC 127.0.0.1:8091（file 注册/存储，Docker）
        │            ├─ State: CreateOrder      → CheckoutTxService.prepare（本地事务：校验、落单、明细、延迟关单 Outbox）
        │            ├─ State: ReserveInventory → InventoryService.reserveForOrder（Feign → mall-product-service）
        │            └─ State: ClearCart        → CartService.clearSelected（Feign → mall-cart-service）
        │   Compensate: CancelOrder ← 订单条件 UPDATE（仅 NOTPAY 可取消）
        │   Compensate: ReleaseInventory ← InventoryService.releaseReservation（已有幂等）
        └─ 状态机实例持久化：DM8 seata_* 三表
```

步骤顺序说明（**关键约束**）：`InventoryService.reserveForOrder` 的幂等锚是
`uk_inventory_reservation_order_item(order_item_id)`，必须有 `orderItemId` 才能预占，因此
`CreateOrder` 必须在 `ReserveInventory` 之前。由此产生两点显式取舍：

1. 库存不足时先落单、再由补偿把订单置为 `CANCELLED`，客户端仍收到失败；
   补偿后订单不可支付，不会造成超卖，也不改变「预占失败必须整体失败」的对外语义。
2. 为防「已落单未预占」的短暂窗口被支付，补偿必须把订单置 `CANCELLED`，
   并保留 `pay_status=NOTPAY` 条件守卫（已支付则补偿不动订单，交由支付链路）。

## 5. 状态机定义

文件：`backend/mall-order-service/src/main/resources/statelang/order-checkout.json`

```json
{
  "Name": "order-checkout",
  "Comment": "下单 Saga：落单 -> 预占库存 -> 清空购物车，失败反向补偿",
  "Version": "0.0.1",
  "StartState": "CreateOrder",
  "States": {
    "CreateOrder": {
      "Type": "ServiceTask",
      "ServiceName": "checkoutSagaAction",
      "ServiceMethod": "createOrder",
      "Input": ["$.[checkout]"],
      "Output": { "createOrderResult": "$.#root" },
      "CompensateState": "CancelOrder",
      "Next": "ReserveInventory"
    },
    "CancelOrder": {
      "Type": "ServiceTask",
      "ServiceName": "checkoutSagaAction",
      "ServiceMethod": "cancelOrder",
      "Input": ["$.[createOrderResult]"]
    },
    "ReserveInventory": {
      "Type": "ServiceTask",
      "ServiceName": "checkoutSagaAction",
      "ServiceMethod": "reserveInventory",
      "Input": ["$.[createOrderResult]"],
      "CompensateState": "ReleaseInventory",
      "Next": "ClearCart"
    },
    "ReleaseInventory": {
      "Type": "ServiceTask",
      "ServiceName": "checkoutSagaAction",
      "ServiceMethod": "releaseInventory",
      "Input": ["$.[createOrderResult]"]
    },
    "ClearCart": {
      "Type": "ServiceTask",
      "ServiceName": "checkoutSagaAction",
      "ServiceMethod": "clearCart",
      "Input": ["$.[createOrderResult]"],
      "Next": "Success"
    },
    "Success": {
      "Type": "Succeed"
    }
  }
}
```

- Seata 2.6.0 的 `States` 是对象 Map（键为状态名），终态用 `{"Type":"Succeed"}`；旧版 `States` 数组 + `End:true` 写法不生效。
- `businessKey` = 订单号，保证同一订单的状态机实例可检索。
- 动作入参/出参统一使用 `Map<String,Object>`（含 `orderNo`、`userId`、`expireTime` 毫秒、`items:[{orderItemId,productId,quantity}]`），避免依赖 Seata 内部序列化对 POJO 的细节。
- 表达式根对象：`Input` 根为上下文变量 Map，故 `$.[checkout]` 取起始参数中的 `checkout`；`Output` 根为动作返回值，`$.#root` 即返回值本身。
- 不配置 `Retry`：与现状一致（现状无重试），失败直接进入补偿；重试语义由调用方/前端控制。
- 补偿触发方式：`sagaBranchRegisterEnable=false`（客户端补偿），`CheckoutSagaService` 在 `startWithBusinessKey` 返回非 `SU` 后显式调用 `stateMachineEngine.compensate(instance.getId(), null)`。失败状态机先向 TC 上报 `CommitRetrying`，补偿完成后 `compensate` 再上报 `Rollbacked`，不会残留待提交全局事务。

## 6. 代码改动清单

### 6.1 依赖与配置

| 文件 | 改动 |
|---|---|
| `backend/pom.xml` | `<properties>` 增加 `<seata.version>2.6.0</seata.version>` |
| `backend/mall-order-service/pom.xml` | 新增依赖 `org.apache.seata:seata-spring-boot-starter:${seata.version}` |
| `backend/mall-order-service/src/main/resources/application.yml` | 新增 `seata:` 配置块（见 §8）；删除 `order.saga.recovery-delay-ms` / `order.saga.recovery-scan-ms` |

### 6.2 新增

| 文件 | 职责 |
|---|---|
| `backend/mall-order-service/src/main/java/cc/ivera/order/infrastructure/config/SeataSagaConfig.java` | 声明 `StateMachineConfig` Bean：`DbStateMachineConfig`，`dataSource`=主 DataSource，`applicationId`=`mall-order-service`，`txServiceGroup`=`${seata.tx-service-group}`，`resources`=`statelang/*.json`，`enableAsync=false`，`sagaJsonParser=jackson`，并注册 `SpringEL`/`Sequence`/`Exception` 表达式工厂。`afterPropertiesSet` 之后强制 `setSagaBranchRegisterEnable(false)`（Seata 会在 `afterPropertiesSet` 内从配置覆盖该值），采用客户端补偿，避免 TC 对 `UN` 实例反复 `branchCommit -> forward`。 |
| `backend/mall-order-service/src/main/java/cc/ivera/order/application/saga/CheckoutSagaAction.java` | `@Component("checkoutSagaAction")`；`createOrder`、`reserveInventory`、`clearCart`、`cancelOrder`（补偿）、`releaseInventory`（补偿）。非 `BizException` 的运行时异常收敛为可序列化的 `BizException`，避免 Feign 异常持有不可序列化 `Target` 导致状态日志落库失败。 |
| `backend/mall-order-service/src/main/java/cc/ivera/order/application/saga/CheckoutSagaService.java` | 生成 `orderNo`、构造起始参数、调用 `StateMachineEngine.startWithBusinessKey("order-checkout", null, orderNo, params)`、完成后回读订单详情；正向非 `SU` 时显式调用 `compensate(instance.getId(), null)` 执行反向补偿，再抛出根因 `BizException`。 |
| `backend/mall-order-service/src/main/resources/statelang/order-checkout.json` | 状态机定义（§5）。 |
| `backend/mall-order-service/src/main/java/cc/ivera/order/interfaces/job/OrderRequestCleanupScheduler.java` | 仅保留 `orderRequestRepository.deleteExpired` 清理（从被删除的恢复调度中拆出）。 |

### 6.3 修改

| 文件 | 改动 |
|---|---|
| `CheckoutServiceImpl.createOrder` | 由 `orderSagaOrchestrator.checkout(...)` 改为 `checkoutSagaService.checkout(...)`；删除 `OrderSagaOrchestrator` 注入。 |
| `CheckoutTxService` | `create(...)` 改为 `prepare(userId, request, orderNo)`：保留商品校验、支付应用校验、落单、明细、`OrderCloseMessageService`；**移除** `inventoryService.reserveForOrder`、`afterRollback`、`cartService.clearSelected`。新增 `loadDetail(orderNo)`（只读）与 `cancelIfUnpaid(orderNo)`（本地事务）。 |
| `OrderRepository` / `OrderInfoMapper.xml` | 新增 `cancelIfUnpaid(orderNo)`：条件 UPDATE `t_order_info`，仅当 `pay_status='NOTPAY'` 且 `order_status` 不在取消/关闭终态时置为取消；复用现有状态常量，不新增无条件 UPDATE。 |
| `CheckoutTxService` 的构造参数 | 移除不再使用的 `CartService`、`InventoryService` 注入（改由 `CheckoutSagaAction` 使用）。 |

### 6.4 删除（自研编排下线，需确认）

- `application/saga/OrderSagaOrchestrator.java`
- `application/saga/OrderSagaService.java`
- `interfaces/job/OrderSagaRecoveryScheduler.java`
- `domain/model/SagaInstance.java`、`domain/enums/SagaStatus.java`（如存在）
- `domain/repository/SagaInstanceRepository.java` 及 `infrastructure/persistence/**` 下的 PO / Mapper / XML / Converter / RepositoryImpl
- `schema.sql` 中 `t_saga_instance` 的建表与索引；保留 `DROP TABLE IF EXISTS t_saga_instance CASCADE;` 用于清理存量库。

不保留 `order.saga.engine=local|seata` 双路径开关：双编排会长期并存两套语义，违反最小改动与单一权威原则。

## 7. 数据库变更（`backend/env/sql/dm8/schema.sql`）

新增三张表，追加在 DROP 守卫与业务表定义之后，保持可重复执行：

```sql
DROP TABLE IF EXISTS seata_state_inst CASCADE;
DROP TABLE IF EXISTS seata_state_machine_inst CASCADE;
DROP TABLE IF EXISTS seata_state_machine_def CASCADE;

CREATE TABLE seata_state_machine_def
(
    id               VARCHAR(128) NOT NULL,
    tenant_id        VARCHAR(32)  NOT NULL,
    app_name         VARCHAR(32)  NOT NULL,
    name             VARCHAR(128) NOT NULL,
    status           VARCHAR(2)   NOT NULL,
    gmt_create       TIMESTAMP(3) NOT NULL,
    ver              VARCHAR(16)  NOT NULL,
    type             VARCHAR(20),
    content          CLOB,
    recover_strategy VARCHAR(16),
    comment_         VARCHAR(256),
    CONSTRAINT pk_seata_state_machine_def PRIMARY KEY (id)
);

CREATE TABLE seata_state_machine_inst
(
    id                  VARCHAR(128) NOT NULL,
    machine_id          VARCHAR(128) NOT NULL,
    tenant_id           VARCHAR(32)  NOT NULL,
    parent_id           VARCHAR(128),
    business_key        VARCHAR(128),
    gmt_started         TIMESTAMP(3) NOT NULL,
    gmt_end             TIMESTAMP(3),
    status              VARCHAR(2)   NOT NULL,
    compensation_status VARCHAR(2),
    is_running          SMALLINT     NOT NULL,
    gmt_updated         TIMESTAMP(3) NOT NULL,
    start_params        CLOB,
    end_params          CLOB,
    excep               BLOB,
    CONSTRAINT pk_seata_state_machine_inst PRIMARY KEY (id)
);
CREATE INDEX idx_seata_sm_inst_business_key ON seata_state_machine_inst (business_key);

CREATE TABLE seata_state_inst
(
    id                       VARCHAR(128) NOT NULL,
    machine_inst_id          VARCHAR(128) NOT NULL,
    name                     VARCHAR(128),
    type                     VARCHAR(20),
    business_key             VARCHAR(128),
    gmt_started              TIMESTAMP(3) NOT NULL,
    service_name             VARCHAR(128),
    service_method           VARCHAR(128),
    service_type             VARCHAR(20),
    is_for_update            SMALLINT,
    status                   VARCHAR(2),
    input_params             CLOB,
    output_params            CLOB,
    excep                    BLOB,
    gmt_end                  TIMESTAMP(3),
    state_id_compensated_for VARCHAR(128),
    state_id_retried_for     VARCHAR(128),
    gmt_updated              TIMESTAMP(3) NOT NULL,
    CONSTRAINT pk_seata_state_inst PRIMARY KEY (id)
);
CREATE INDEX idx_seata_state_inst_machine ON seata_state_inst (machine_inst_id);
```

约束与实测修正：

- 列名必须与 `seata-saga-engine-store` 的 `StateLangStoreSqls` / `StateLogStoreSqls` 逐字对齐；`seata_state_inst` 必须包含 `gmt_updated`（2.6.0 的插入/更新 SQL 使用，SELECT 不含），`seata_state_machine_inst` 必须包含 `is_running` / `gmt_updated`。
- `excep` 必须是 `BLOB`：Seata 用 JDK 序列化写 `byte[]` 并经 `ResultSet.getBytes` 读取；DM8 的 `CLOB` 会把字节转成十六进制文本，读回后报 `StreamCorruptedException: invalid stream header`（实测首 4 字节为 ASCII `ACED`）。
- `input_params` / `output_params` / `start_params` / `end_params` 使用 JSON 序列化（`sagaJsonParser=jackson`），保留 `CLOB`。
- 存量库迁移：删除实例表后按本 DDL 重建（DM8 不支持 `CLOB -> BLOB` 的 `ALTER ... MODIFY`）；定义表可保留。

## 8. 配置

```yaml
seata:
  enabled: ${SEATA_ENABLED:true}
  application-id: mall-order-service
  tx-service-group: ${SEATA_TX_GROUP:mall_tx_group}
  enable-auto-data-source-proxy: false
  registry:
    type: file
  service:
    vgroup-mapping:
      mall_tx_group: default
    grouplist:
      default: ${SEATA_SERVER_ADDR:127.0.0.1:8091}
  saga:
    enabled: ${SEATA_SAGA_ENABLED:true}
```

- 不写入任何密钥；TC 控制台默认账号由 Seata 镜像提供，仅本地使用。
- `seata.enabled` 默认 `true`：下单已依赖状态机引擎，Seata TC 成为运行时依赖。TC 不可达时服务仍可启动（starter 异步重连），但下单会失败。
- `enable-auto-data-source-proxy=false`：不启用 AT，不创建 `undo_log`，DM8 DataSource 不被代理。

## 9. 本地 TC 启动

```powershell
docker run -d --name mall-seata -p 8091:8091 -p 7091:7091 apache/seata-server:2.6.0
```

- 8091：TC 服务端口；7091：控制台（查看/重试/终止状态机实例）。
- file 注册 + file 存储，客户端用 `registry.type=file` + `grouplist` 直连，不依赖 Nacos 注册中心。
- 生产环境替换为 DB/集群存储与 Nacos 注册，属部署事项，不在本次代码范围。

## 10. 风险与兼容性

| 风险 | 说明 | 处置 |
|---|---|---|
| **Groovy 与 JDK 21** | `seata-saga-engine` 依赖 Groovy 做表达式求值，若传递版本为 2.4.x，在 JDK 21 上可能无法编译/执行表达式 | T1 先做最小状态机实跑；失败则停止并报告，不进入业务改造。可选方案：显式升级 Groovy、或改用引擎支持的其它表达式工厂；不静默降级 |
| Spring Boot 3.5 兼容 | starter 已提供 `AutoConfiguration.imports`，但需实跑确认 | T1 启动验证 |
| DM8 方言 | 引擎 SQL 为通用 JDBC 占位符，需验证 `TIMESTAMP(3)`/`CLOB`/`version` 与分页语句 | T3 建表 + 实例写入/查询验证 |
| TC 成为运行时依赖 | 下单强依赖 TC 可用性 | README 明确；本地用 Docker；`seata.enabled` 可环境变量关闭（关闭后下单不可用，属预期） |
| 行为变化：清购物车失败 | 现状 `afterCommit` 清购物车失败不影响已提交订单；Saga 下会触发补偿取消订单 | 接受并记录：购物车未清空时用户可重试，订单不残留 |
| 行为变化：失败留痕 | 库存不足会留下 `CANCELLED` 订单行 | 接受并记录；订单不可支付、库存不变 |
| 并发 | 补偿的订单取消是条件 UPDATE；预占/释放沿用现有唯一键与 CAS | 不新增 `select ... for update` |

## 11. 回滚

1. 代码整体回退到迁移前提交（自研编排与 `t_saga_instance` 从 git 历史恢复）。
2. 删除 `seata_state_machine_def/inst/state_inst` 三表（或保留空表，不影响其它业务）。
3. 停止并删除 `mall-seata` 容器。
4. 无数据迁移，无存量数据格式变化。

## 12. 验证（完成标准）

1. `cd backend; mvn clean test` 通过（编译门禁）。
2. `schema.sql` 中三张 Seata 表可在 DM8 重复执行；`seata_state_machine_inst` 能写入并查询。
3. 启动 `mall-order-service`：日志出现 TM/RM 注册成功；无 `undo_log` 相关报错。
4. 正常下单：订单/明细/预占/Outbox 正确；Seata 控制台实例状态为完成；`seata_state_machine_inst.status=SU`，`compensation_status` 为空，`CreateOrder/ReserveInventory/ClearCart` 均为 `SU`。
5. 库存不足：接口返回失败；订单为 `CLOSED + CANCELLED`；`seata_state_machine_inst.compensation_status=SU`，`seata_state_inst` 出现 `CancelOrder=SU`（`ReleaseInventory` 允许幂等 `SU`）；`t_inventory_reservation` 无 `LOCKED` 残留；库存四桶守恒；日志无 `StreamCorruptedException` / `StateMachine forward failed` / TC `branchCommit` 重试循环，TC 全局事务最终为 `Rollbacked`。
6. 同一 `Idempotency-Key` 重放：只产生一个订单，返回原结果。
7. 同一订单号重复执行状态机（人工重试）：`CreateOrder`/`ReserveInventory`/`CancelOrder`/`ReleaseInventory` 均幂等，无重复流水。
8. `CODE_INTRO.md`、`README.md` 与实现一致。

## 13. 需你确认的决策

- **A1**：退款、关单不迁移到 Seata Saga（§2.2），是否同意？
- **A2**：删除自研 `OrderSagaOrchestrator` / `OrderSagaService` / `OrderSagaRecoveryScheduler` / `t_saga_instance`（§6.4），是否同意？
- **A3**：接受「先落单、库存不足再补偿取消」的 Saga 步骤顺序与遗留 `CANCELLED` 订单行（§4），是否同意？
- **A4**：接受 Seata TC 成为下单的运行时依赖、`seata.enabled` 默认 `true`（§8），是否同意？
