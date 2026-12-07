# Seata Saga 历史实例清理实现计划

## 仓库调研结论

**现状**：下单 Saga 由 `mall-order-service` 内嵌驱动（[SeataSagaConfig.java](file:///d:/release/mall/backend/mall-order-service/src/main/java/cc/ivera/order/infrastructure/config/SeataSagaConfig.java)），实例与状态明细持久化在 DM8 的 `seata_state_machine_inst` / `seata_state_inst`（[schema.sql#L1479-L1527](file:///d:/release/mall/backend/env/sql/dm8/schema.sql#L1479-L1527)）。两表无外键，仅靠 `machine_inst_id` 逻辑关联。

**官方机制核实**（本机 `seata-all-2.6.0-sources.jar`）：
- `StateLogStoreSqls` 只有 `INSERT / UPDATE / SELECT`，无 `DELETE`；
- `StateLogStore.clearUp()` 只清理线程上下文与事务绑定，不删库；
- `status=SU` 且 `compensation_status=null` 的实例调用 `forward` 直接返回，不会再推进——这类实例超过保留期后可安全清理。

**项目约束**（AGENTS.md）：
- Seata 表由订单服务读写，清理逻辑归属 `mall-order-service`；
- DB schema 变更只改 `backend/env/sql/dm8/schema.sql`，保持可重复执行；
- 关键状态推进用 CAS 条件更新，禁止 `SELECT FOR UPDATE`；
- 定时任务必须有全局开关，多实例用分布式锁串行；
- 测试基线为不启动 Spring、不依赖 DM8 的纯单测 / Mockito 单测。

**现有模式参照**：[OrderRequestCleanupScheduler.java](file:///d:/release/mall/backend/mall-order-service/src/main/java/cc/ivera/order/interfaces/job/OrderRequestCleanupScheduler.java) 走 `interfaces/job → domain.repository → infrastructure`，`@MapperScan(basePackages="cc.ivera")` 全量扫描。

**README 现状**：第 2002 行写着"暂不引入应用侧重删，待后续按官方机制评估归档"——本任务将其改为已落地。

## 清理范围（保守终态）

只清理同时满足以下全部条件的**根实例**：

```text
status = 'SU'
AND compensation_status IS NULL
AND is_running = 0
AND parent_id IS NULL
AND gmt_end < cutoff
AND NOT EXISTS (子实例 parent_id = 本实例 id)
```

- 不清理：`RU / UN / FA / SK`、补偿中、已补偿、仍运行、有子实例的记录；
- 永不删除：`seata_state_machine_def`。

## 文件与模块

### 1. 数据库 schema
- `backend/env/sql/dm8/schema.sql`：在 `seata_state_machine_inst` 建表后追加清理索引
  ```sql
  CREATE INDEX idx_seata_sm_inst_cleanup ON seata_state_machine_inst (status, is_running, gmt_end, id);
  ```

### 2. 订单服务 domain 层
- `backend/mall-order-service/src/main/java/cc/ivera/order/domain/repository/SagaHistoryRepository.java`（新增端口）
  - `List<String> findCleanableInstanceIds(Date cutoff, int limit)`
  - `int deleteStateInstancesByMachineInstIds(List<String> ids)`
  - `int deleteMachineInstancesTerminalBefore(Date cutoff, List<String> ids)`

### 3. 订单服务 infrastructure 层
- `.../infrastructure/persistence/mapper/SagaHistoryMapper.java`（新增，`@Mapper`，注解 SQL，不继承 BaseMapper、不建 PO）
  - 注解 SQL 直接返回 `List<String>` / `int`，避免为 Seata 表建领域模型
- `.../infrastructure/persistence/repository/SagaHistoryRepositoryImpl.java`（新增实现）

### 4. 订单服务 application 层
- `.../application/SagaHistoryCleanupService.java`（新增接口）
- `.../application/impl/SagaHistoryCleanupServiceImpl.java`（新增，`@Transactional` 单批事务）
  - 循环：查一批 ID → 删 `seata_state_inst` → 条件删 `seata_state_machine_inst` → 数量不符抛异常回滚
  - 空列表短路；每批最多 500 条

### 5. 订单服务 interfaces 层
- `.../interfaces/job/SagaHistoryCleanupScheduler.java`（新增）
  - `@ConditionalOnProperty(prefix="order.saga-history", name="clean-enabled", havingValue="true")`（matchIfMissing=false，默认关闭）
  - `@Scheduled(fixedDelayString="${order.saga-history.clean-scan-ms:600000}")`
  - `DistributedLockTemplate.tryExecute("scheduler:saga-history-cleanup", ...)` 串行
  - 单批失败只记录日志，不中断后续批次

### 6. 配置
- `backend/mall-order-service/src/main/resources/application.yml`：新增
  ```yaml
  order:
    saga-history:
      clean-enabled: false        # 默认关闭，运维确认备份后显式开启
      retention-days: 30          # 成功实例保留天数
      clean-scan-ms: 600000       # 清理扫描周期，默认 10 分钟
  ```
- `backend/nacos/config/mall-order-service.yaml`：同步相同配置段（NACOS_ENABLED 时以配置中心为准）

### 7. 测试
- `backend/mall-order-service/src/test/java/cc/ivera/order/application/impl/SagaHistoryCleanupServiceImplTest.java`（新增，Mockito 纯单测，不启 Spring / 不依赖 DM8）
  - 用例：空列表短路不删；正常批次先删明细再删实例；实例删除数与选中数不符抛异常回滚；非空批次循环直到查空

### 8. 文档
- `README.md`：
  - 15.11 定时任务表新增 `SagaHistoryCleanupScheduler` 行
  - 配置项表新增 `order.saga-history.*` 三项
  - 第 2002 行"暂不引入应用侧重删"改为已落地说明（默认关闭、仅清 SU 根实例、需备份后开启）
- `OPTIMIZE.md`：P2-6 遗留项补"处理进展"，标记已按官方机制评估后落地保守清理
- `AGENTS.md`：§1 项目事实基线中关于 Seata 表的描述补充清理任务归属（如原文有该句）

## 依赖顺序的实现步骤

1. schema.sql 加索引（先于代码，保证部署后查询有索引）
2. domain 端口 `SagaHistoryRepository`
3. infrastructure `SagaHistoryMapper`（注解 SQL）+ `SagaHistoryRepositoryImpl`
4. application `SagaHistoryCleanupService` + impl（事务编排）
5. interfaces `SagaHistoryCleanupScheduler`（开关 + 锁 + 调度）
6. application.yml + Nacos 配置同步
7. 单测 `SagaHistoryCleanupServiceImplTest`
8. README / OPTIMIZE / AGENTS 文档同步
9. `mvn clean test`（JDK 21）验证全绿

## 关键 SQL（infrastructure 注解）

查询可清理实例：
```sql
SELECT id FROM seata_state_machine_inst
WHERE status = 'SU'
  AND compensation_status IS NULL
  AND is_running = 0
  AND parent_id IS NULL
  AND gmt_end < #{cutoff}
  AND NOT EXISTS (
    SELECT 1 FROM seata_state_machine_inst c WHERE c.parent_id = seata_state_machine_inst.id
  )
ORDER BY gmt_end ASC, id ASC
LIMIT #{limit}
```

删明细：
```sql
DELETE FROM seata_state_inst WHERE machine_inst_id IN
<foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
```
（注：`IN` 列表用 MyBatis 注解的 `@Delete` + `<script>` 包裹 foreach）

条件删实例（终态 CAS 守卫）：
```sql
DELETE FROM seata_state_machine_inst
WHERE id IN (...)
  AND status = 'SU'
  AND compensation_status IS NULL
  AND is_running = 0
  AND gmt_end < #{cutoff}
```
impl 中校验返回行数 == 选中行数，否则抛异常触发事务回滚。

## 依赖与考量

- **DM8 兼容性**：`LIMIT`、`IN <foreach>`、`NOT EXISTS` 子查询、`IS NULL` 均为标准 SQL，DM8 支持；不使用 `CURRENT_TIMESTAMP`，cutoff 由 Java `Date` 传入（应用时钟 Asia/Shanghai，符合项目约束）。
- **不建 PO / 不继承 BaseMapper**：Seata 表不属于订单领域模型，清理只需 ID 与行数，注解 SQL 直接返回，避免无意义的对象映射。
- **事务**：单批 500 条在一个 `@Transactional` 内完成明细+实例删除，数量校验失败回滚；批次间无事务依赖，单批失败不影响其它批次。
- **默认关闭**：`clean-enabled` 默认 `false`，部署后不会自动删数据；运维完成候选数量统计与备份后，通过 Nacos 显式开启。
- **不删 `seata_state_machine_def`**：引擎启动需回读定义，删除会导致状态机无法加载。

## 验证

- 后端 `cd backend; mvn clean test`（JDK 21）全绿，含新增单测
- `Grep "select \\*" backend/mall-order-service/src` 无新增违规（AGENTS §5 要求显式列清单，但本清理只用 `SELECT id`，已合规）
- `git status` 确认改动文件与计划一致，无无关格式化

## 风险

- **误删在途实例**：查询条件严格限定 `SU + compensation_status IS NULL + is_running=0 + 无子实例`，且删除时带相同终态 CAS 守卫；`forward` 对 SU+comp-null 实例直接返回不推进，理论上无 race。
- **DM8 删除大表慢**：每批 500 条 + 清理索引 `(status, is_running, gmt_end, id)` 支撑范围扫描，单批事务短小。
- **已删数据不可恢复**：配置默认关闭 + 文档要求运维先备份；代码开关可随时停掉后续删除，但已删行需靠备份恢复。
- **Nacos 与本地配置漂移**：两处配置同步新增，NACOS_ENABLED=true 时以 Nacos 为准，false 时走本地兜底。
