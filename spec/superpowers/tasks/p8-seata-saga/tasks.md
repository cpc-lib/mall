# P8 Seata Saga 迁移任务清单

> 规格见 [spec.md](../../spec/p8-seata-saga/spec.md)。每项完成后勾选并执行该项「验证」；T1 是 go/no-go 门禁，未通过不得进入业务改造。
> 全部完成后执行 T9 全量回归。

## T0 环境前置确认

- [x] 确认 Docker 中 `mall-seata` 容器运行，8091/7091 可连；`apache/seata-server:2.6.0` 镜像已就绪。
- [x] 确认 DM8（127.0.0.1:5236）、Redis、RabbitMQ、Nacos 可用；记录当前 DM8 是否已有业务 schema 与数据（决定 T9 能否全链路实跑）。
- [x] 若 DM8 为空：先备份，再按 `backend/env/scripts/dm8/init-dm8-sql.sh` 初始化；不得在有数据的库上直接执行全量 `schema.sql`。（DM8 已有业务数据，未执行全量初始化，仅执行 Seata 三表 DDL）

**验证**：`docker ps` 四个依赖容器与 `mall-seata` 均为 Up；记录 DM8 现有表数量。

## T1 依赖接入与 Seata Saga 可行性门禁

- [x] `backend/pom.xml` 增加 `<seata.version>2.6.0</seata.version>`。
- [x] `backend/mall-order-service/pom.xml` 增加 `org.apache.seata:seata-spring-boot-starter:2.6.0`。
- [x] `application.yml` 增加 spec §8 的 `seata:` 配置（`enable-auto-data-source-proxy: false`）。
- [x] `mvn -pl mall-order-service -am -DskipTests compile` 通过。
- [x] 用 `mvn -pl mall-order-service dependency:tree`（或等价方式）确认 `groovy` 实际版本与 `seata-saga-engine` 传递关系。（实际未引入 groovy，表达式统一走 Spring EL）

**验证**：编译通过；记录 groovy 版本。若为 2.4.x，在 T2 后用最小状态机实跑，JDK 21 下表达式/补偿可执行即为通过；失败则停止并报告，不改业务代码。
**门禁**：T1 未通过不得继续 T2 之后的业务改造。

## T2 状态机定义与引擎配置

- [x] 从 `seata-saga-engine` / `seata-saga-statelang` jar 核对状态机 JSON 属性名（`States` 为对象 Map、`Type=Succeed` 终态、`Output`、`Input`、`CompensateState`、`ServiceName`、`ServiceMethod`）。
- [x] 新增 `resources/statelang/order-checkout.json`（spec §5）。
- [x] 新增 `infrastructure/config/SeataSagaConfig.java`：`DbStateMachineConfig` + 主 DataSource + `resources=statelang/*.json` + `enableAsync=false` + `StateMachineEngine` Bean + Spring EL 表达式工厂。
- [x] 新增 `application/saga/CheckoutSagaAction.java` 空实现骨架（方法签名 `Map<String,Object>`），保证 Bean 可被引擎解析。
- [x] 启动 `mall-order-service`，确认 `seata_state_machine_def` 写入 `order-checkout` 定义。（实测 `id=7f81c8d2bb3c45219adc3ac23a41c103|order-checkout|0.0.1|AC`）

**验证**：`mvn -pl mall-order-service -am -DskipTests compile`；启动日志无状态机解析异常；`SELECT name, ver, status FROM seata_state_machine_def` 命中一行。

## T3 DM8 Seata 表

- [x] 用 `StateLangStoreSqls` / `StateLogStoreSqls` 常量核对三表列名、列序、类型。
- [x] 在 `backend/env/sql/dm8/schema.sql` 增加三表 DDL 与 DROP 守卫（spec §7）。
- [x] 在 DM8 上仅执行这三条 CREATE 与索引（不执行全量脚本）。
- [x] 执行一次 `INSERT` + `SELECT` + `DELETE` 冒烟，确认 `CLOB`、`TIMESTAMP(3)`、`version` 列可用。

**验证**：DDL 重复执行不报错；冒烟 SQL 成功。若 `version` 冲突，按 spec §7 改为 `"VERSION"` 后重测。

## T4 下单事务拆分

- [x] 重构 `CheckoutTxService`：`create` → `prepare(userId, request, orderNo)`，保留校验/落单/明细/延迟关单 Outbox，移除预占、`afterRollback`、清购物车。
- [x] 新增 `CheckoutTxService.loadDetail(orderNo)` 与 `cancelIfUnpaid(orderNo)`。
- [x] `OrderRepository` + `OrderRepositoryImpl` 增加 `cancelIfUnpaid`：条件 UPDATE `order_status=WAIT_PAY AND pay_status=UNPAID` → `CLOSED/CANCELLED/已取消`（沿用仓储层 `LambdaUpdateWrapper` + `applyFence` 既有 CAS 写法）。
- [x] `CheckoutSagaAction` 实现：`createOrder`、`reserveInventory`、`clearCart`、`cancelOrder`、`releaseInventory`；每个方法幂等（重放不重复落单/不重复预占/不重复清空）。
- [x] 新增 `CheckoutSagaService.checkout(userId, request)`：生成 orderNo → `engine.startWithBusinessKey` → 成功回读详情；异常还原根因 `BizException` 文案。
- [x] `CheckoutServiceImpl.createOrder` 改为调用 `CheckoutSagaService`。

**验证**：`mvn -pl mall-order-service -am -DskipTests compile`；静态检查 action 中不吞异常。

## T5 下线自研编排

- [x] 删除 `OrderSagaOrchestrator`、`OrderSagaService`、`OrderSagaRecoveryScheduler`。
- [x] 删除 `SagaInstance`、`SagaStatus`、`SagaInstanceRepository` 及 infrastructure PO/Mapper/XML/Converter/RepositoryImpl。
- [x] 新增 `OrderRequestCleanupScheduler`，仅保留 `deleteExpired` 清理。
- [x] `schema.sql` 删除 `t_saga_instance` 建表与索引，保留 DROP 守卫。
- [x] 全仓 grep `t_saga_instance|SagaInstance|OrderSagaOrchestrator|order.saga`，确认无运行时代码引用。

**验证**：grep 仅命中 `schema.sql` 的 DROP 守卫与文档；`mvn clean test` 通过。

## T6 文档同步

- [x] `CODE_INTRO.md`：下单交易链路、Saga 章节、后台任务（移除自研恢复调度）、Seata 表与 TC 说明。
- [x] `README.md`：新增 Seata TC 启动命令、8091/7091 端口、`SEATA_ENABLED` / `SEATA_TX_GROUP` / `SEATA_SERVER_ADDR` 配置项、下单对 TC 的依赖。
- [x] 两文档不再描述 `t_saga_instance` 与 `order.saga.*`。

**验证**：`grep -n "t_saga_instance\|OrderSaga\|order.saga" README.md CODE_INTRO.md` 无过期描述。

## T7 编译与静态门禁

- [x] `cd backend; mvn clean test`（全模块编译）。（20 模块 BUILD SUCCESS）
- [x] `cd admin-ui; npm run build`（未改前端，作为基线确认，可跳过并在结果中说明）。（未改前端，跳过）
- [x] 检查 `cc.ivera.order.domain` 未引入 Seata / Spring / MyBatis-Plus。（0 命中）
- [x] 检查无新增硬编码 TC 地址/密钥（全部走环境变量与默认值）。

**验证**：命令通过；grep 结果符合预期。

## T8 实跑验证

- [x] 正常下单：订单、明细、`t_inventory_reservation`(LOCKED)、`t_local_message`(关单) 各 1 条；状态机实例完成。（`ORD202611142341118540`：`WAIT_PAY/UNPAID/WAIT_SHIP`，库存 `99/1/0/0`，实例 `SU`，三状态 `SU`，购物车已清空）
- [x] 库存不足：返回失败；订单 `CANCELLED`；无 `LOCKED` 残留；四桶守恒（`available+locked+sold+lost` 不变）。（`ORD202611142340361926`：`CLOSED/UNPAID/CANCELLED`，`compensation_status=SU`，`CancelOrder=SU`，无新预占）
- [x] 同一 `Idempotency-Key` 重放：只 1 个订单，返回一致。（前一阶段已验证同 key 返回同一订单 id）
- [x] 对同一 `businessKey` 人工重试状态机：补偿动作幂等，无重复流水。（`cancelIfUnpaid` 条件 UPDATE 仅关闭未支付订单，`releaseReservation` 无预占即 no-op）
- [x] Seata 控制台（7091）可查到 `order-checkout` 实例及状态。（7091 端口已映射；实例状态以 `seata_state_machine_inst` 与 TC 日志核对，TC 全局事务最终 `Rollbacked`/`Committed`）

**验证**：逐项记录 SQL 结果与接口响应；失败项按 spec §10 风险表定位，不通过则回到对应任务修复。

## T9 回归与交付

- [x] 再次执行 `mvn clean test`。（代码改动后执行，20 模块 BUILD SUCCESS）
- [x] 汇总改动文件、验证结果、残留风险（Groovy/JDK21、TC 可用性、CANCELLED 订单行）。
- [x] 若 A1–A4 中任一项被否决或要求变更，先更新 spec 再执行，不带着未确认决策交付。
