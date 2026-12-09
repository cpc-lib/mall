# 实施计划：DM8 同实例多 Schema 拆分

## S1. schema.sql 标记化

- 每个表组前加 `-- @@schema <NAME>`；DROP 按 schema 分组置于文件顶部，Seata TC 与遗留清理固定 `SYSDBA`。
- `t_local_message`/`t_consumer_dedupe` 从共享区块移到文件末尾，按 7 个 schema 各建一份（各带 DROP）。
- 管理员、券模板、支付渠道/应用、商品、区划、TC 分布式锁等 `INSERT` 用 `-- @@seed start/end` 包裹。
- 校验：脚本核对 58 个 `CREATE TABLE`（44 业务/Seata + 7×2 infra）与归属映射一致，seed 标记成对。

## S2. 执行器

- `init-dm8-sql.sh`：`sed` 将 `-- @@schema X` 翻译为 `SET SCHEMA X;`；注释过滤前先翻译；首次初始化前创建 7 个账号；必需表校验改为 `ALL_TABLES` + owner。
- `init-it-db.ps1`：过滤 `@@` 行并固定 `SET SCHEMA MALL_IT`，不改变现有 IT 命令。

## S3. 账号与数据源

- 新增 `backend/scripts/init-dm8-users.ps1`：`CREATE USER` + `GRANT RESOURCE`，密码来自 `-Password`/`DM_APP_PASSWORD`。
- 7 个服务 `application.yml` 与 7 份 Nacos 配置统一为 `DM_<域>_SCHEMA/USER/PASSWORD`。

## S4. 迁移脚本

- 新增 `backend/scripts/migrate-dm8-multischema.ps1`：停服检查 → dexp 备份 → 源表存在性/行数预检 → 建号 → 结构（跳过 seed 与 `SYSDBA` 分组）→ 按列元数据 `SET IDENTITY_INSERT` 全量复制 → 校验（行数、库存四桶、支付成交双唯一、退款不超付、IDENTITY 接续）→ 报告。
- 跳过 `t_local_message`、`t_consumer_dedupe`、Saga 历史实例；源库缺失表跳过复制并在目标建空表。

## S5. 演练

- 停服 → 迁移 → 发布 Nacos → 启动 → 10 服务健康检查 + 16 步严格冒烟。
- 回滚：停服 → 恢复旧 Nacos → 启动验证回到 `SYSDBA` → 再发布新配置恢复多 schema。

## S6. 回归与文档

- `mvn -B -ntp test`（216 条）、`mvn verify -Pdb-it`（20 条）。
- 同步 `README.md` 第 10/15 章、`AGENTS.md`、`backend/docs/DAMENG_DM8_OPERATIONS.md`、`HANDOFF.md`、`ISSUE.md`。

## 风险

- IDENTITY 主键接续：迁移中用 `SET IDENTITY_INSERT` 显式复制并用 `t_product` 克隆行验证。
- 配置双源：本地 `application.yml` 与 Nacos 必须同时更新。
- Seata：Saga 三表随订单数据源进入 `MALL_ORDER`；TC 四表留 `SYSDBA`，启动成功需以真实下单验证。
- 切换窗口单向写：回滚到 `SYSDBA` 会丢失新 schema 写入，需补拷或明确丢弃。
