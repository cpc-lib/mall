# 达梦 DM8 运维与初始化说明

## 1. 启动 DM8

```bash
bash env/scripts/dm8/start-dm8.sh
```

脚本启动容器后会自动校验 6 张必需业务表（`MALL_PAYMENT.T_PAYMENT_CHANNEL`、`MALL_PAYMENT.T_PAYMENT_APP`、`MALL_ORDER.T_ORDER_INFO`、
`MALL_PAYMENT.T_PAYMENT_INFO`、`MALL_PRODUCT.T_PRODUCT`、`MALL_REFUND.T_REFUND_INFO`）：仅当有表缺失（全新或不完整 schema）时才自动执行初始化 SQL；
表齐全时直接跳过，不触碰已有数据。看到 `DM8 就绪：必需业务表校验通过` 后再启动后端。

初始化前脚本会确保 7 个应用账号/schema 存在（`MALL_USER`、`MALL_CART`、`MALL_PRODUCT`、`MALL_ORDER`、`MALL_PAYMENT`、
`MALL_REFUND`、`MALL_BILL`），密码取 `DM_APP_PASSWORD`，未设置时回退 `DM_PASSWORD`。

默认使用：

```text
image=registry.cn-hangzhou.aliyuncs.com/snow-io/dm8:latest
container=payment-demo-dm8
port=5236
username=SYSDBA
password=Cpc2026#@Dm
schema=SYSDBA
```

## 2. 初始化 SQL

```bash
bash env/scripts/dm8/init-dm8-sql.sh
```

脚本会按文件名顺序执行容器内 `/dm8-init/*.sql`。宿主机对应目录是：

```text
env/sql/dm8
```

带 `--if-missing` 参数时，脚本先检测必需业务表：齐全则直接跳过（不破坏已有数据），缺失才执行破坏性重建。`start-dm8.sh`
内部正是以该方式自动调用的。

`schema.sql` 通过 `-- @@schema <NAME>` 标记每张表所属限界上下文，`init-dm8-sql.sh` 会翻译为 `SET SCHEMA <NAME>;`；
`-- @@seed start/end` 标记种子数据区间。单 schema 集成测试库（`init-it-db.ps1`）会过滤全部 `@@` 行并固定 `SET SCHEMA MALL_IT`，
因此测试库结构仍是单 schema。

脚本内部用 `disql` 执行 SQL，并为容器设置 UTF-8 locale：`schema.sql` 中的中文 `COMMENT` / `INSERT` 在 POSIX locale 下会被
`disql` 判为非法字符（`[-70037] String not integrated`），导致初始化中途失败。可用 `DM_LOCALE` 覆盖默认值 `zh_CN.utf8`。

## 3. 登录验证

```bash
docker exec -it payment-demo-dm8 bash
cd /home/dmdba/dmdbms/bin
./disql SYSDBA
# 交互输入密码：Cpc2026#@Dm
```

密码同时包含 `#` 和 `@`，不能写成 `./disql SYSDBA/'Cpc2026#@Dm'`：`#` 会被 `disql` 当作扩展选项起点，`@` 会被当作连接符，
表现为打印 `CONN` 用法或 `[-2501] Invalid username or password`。需要非交互连接时用双引号包裹密码：

```bash
./disql 'SYSDBA/"Cpc2026#@Dm"@127.0.0.1:5236'
```

## 4. 应用连接

`src/main/resources/application.yml` 按限界上下文连接各自 schema/账号（以订单服务为例）：

```yaml
spring:
  datasource:
    driver-class-name: dm.jdbc.driver.DmDriver
    url: jdbc:dm://${DM_HOST:127.0.0.1}:${DM_PORT:5236}?schema=${DM_ORDER_SCHEMA:MALL_ORDER}&connectTimeout=30000&socketTimeout=60000
    username: ${DM_ORDER_USER:MALL_ORDER}
    password: ${DM_ORDER_PASSWORD:${DM_PASSWORD:Cpc2026#@Dm}}
```

各服务前缀：`DM_USER_*`、`DM_CART_*`、`DM_PRODUCT_*`、`DM_ORDER_*`、`DM_PAYMENT_*`、`DM_REFUND_*`、`DM_BILL_*`；
未单独设置密码时回退 `DM_PASSWORD`。BFF 与网关不连接数据库。

## 5. 清库重建

谨慎执行，下面命令会删除 `dm8-data` 数据卷：

```bash
docker compose -f env/docker-compose.yml down -v
bash env/scripts/dm8/start-dm8.sh
bash env/scripts/dm8/init-dm8-sql.sh
```

## 6. 同实例多 schema 迁移与回滚

### 6.1 创建应用账号

```powershell
$env:DM_SYSDBA_PWD='<sysdba密码>'; $env:DM_APP_PASSWORD='<应用账号密码>'
powershell -ExecutionPolicy Bypass -File backend/scripts/init-dm8-users.ps1
```

脚本可重复执行：用户已存在时只补 `GRANT RESOURCE`，不修改密码。`init-dm8-sql.sh` 也会在首次初始化前自动建号。

### 6.2 迁移演练

```powershell
# 1) 停止全部后端服务
powershell -ExecutionPolicy Bypass -File backend/scripts/stop-services.ps1

# 2) 备份 + 建号 + 结构 + 数据复制 + 校验（dexp 备份写入 backend/logs）
powershell -ExecutionPolicy Bypass -File backend/scripts/migrate-dm8-multischema.ps1

# 3) 发布 7 份 Nacos 配置（仓库 backend/nacos/config/mall-*-service.yaml）
# 4) 启动并检查 /actuator/health，确认每个服务只以对应 MALL_* 账号连库
powershell -ExecutionPolicy Bypass -File backend/scripts/start-services.ps1

# 5) 冒烟
powershell -ExecutionPolicy Bypass -File backend/scripts/e2e-smoke.ps1 -Strict -AdminPassword 'Admin@123456'
```

迁移规则：结构跳过 `@@seed` 与 `SYSDBA` 分组；业务数据按表全量复制，`SET IDENTITY_INSERT` 保留主键；
`t_local_message`/`t_consumer_dedupe` 不迁移（目标留空）；Saga 历史实例不迁移；`seata_state_machine_def` 随订单 schema 复制；
Seata TC 三表与 `distributed_lock` 留在 `SYSDBA`。校验覆盖逐表行数、库存四桶总和、`t_payment_deal` 双唯一、
退款不超付与 IDENTITY 接续。

### 6.3 回滚

停服 → 将 `backend/nacos/config` 中 7 份配置恢复为拆分前版本（或恢复 Nacos 历史版本）→ 启动即可回到 `SYSDBA`。
切换窗口内写入新 schema 的数据不在 `SYSDBA`，需按单号补拷到 `SYSDBA` 或明确丢弃；建议低峰停写执行。

## 7. 常见问题

### password must between 9 and 48

达梦初始化密码必须 9 到 48 位。当前默认密码 `Cpc2026#@Dm` 满足要求。

### [CHARSET] value error

启动参数需要设置字符集。当前 compose 同时配置了：

```yaml
CHARSET: "1"
UNICODE_FLAG: "1"
```

### file dm.key not found

这是试用 license 提示，不是数据库初始化失败的根因。

### 无效的表或视图名 t_payment_channel

这表示后端当前连接的 DM8 schema 中没有运行时配置表。请确认应用 `application.yml` 或环境变量中的 `DM_HOST`、`DM_PORT`
以及对应的 `DM_<域>_SCHEMA` / `DM_<域>_USER` / `DM_<域>_PASSWORD` 与执行初始化 SQL 的数据库实例一致（7 个域各自独立 schema）。

不要通过开启 MySQL 兼容模式处理这个问题。本项目的 DM8 初始化脚本使用达梦原生兼容的 `ALL_TABLES` 存在性检查和标准 DDL。

初始化脚本结束前会校验 `MALL_PAYMENT.T_PAYMENT_CHANNEL`、`MALL_PAYMENT.T_PAYMENT_APP`、`MALL_ORDER.T_ORDER_INFO`、
`MALL_PAYMENT.T_PAYMENT_INFO`、`MALL_PRODUCT.T_PRODUCT`、`MALL_REFUND.T_REFUND_INFO` 六张表；只有校验通过才会输出
`DM8 SQL 初始化完成。`

后端启动时若支付配置表不可用，会以空的 DB 配置缓存继续并打印简短告警；商品、订单、支付流水、退款和配置管理流程仍依赖这些运行时表，必须先对应用实际连接的
DM8 schema 执行完整初始化 SQL。

如果库中已有业务数据，不要直接运行完整初始化脚本清库重建；应先备份或只执行必要的兼容 DDL。

当前版本包含已发货退款商品去向审计、账账核对与送达超时自动确认收货升级。存量库升级前先检查字段和索引：

```sql
SELECT COLUMN_NAME
FROM USER_TAB_COLUMNS
WHERE TABLE_NAME IN ('T_REFUND_ORDER', 'T_BILL_RECONCILE_DISCREPANCY')
  AND COLUMN_NAME IN ('GOODS_DISPOSITION', 'LOCAL_BIZ_NO', 'LOCAL_LEDGER_NO', 'LOCAL_SERIAL_NO');

SELECT COLUMN_NAME
FROM USER_TAB_COLUMNS
WHERE TABLE_NAME = 'T_REFUND_INFO' AND COLUMN_NAME = 'FENCE_TOKEN';

SELECT INDEX_NAME
FROM USER_INDEXES
WHERE INDEX_NAME IN ('IDX_PAYMENT_ORDER_CHANNEL_STATUS_PAID_TIME', 'IDX_REFUND_ORDER_STATUS_SUCCESS_TIME', 'IDX_SHIPMENT_STATUS_DELIVERED_TIME');
```

仅对缺失对象执行一次：

```sql
ALTER TABLE t_refund_info ADD fence_token BIGINT DEFAULT 0 NOT NULL;
COMMENT ON COLUMN t_refund_info.fence_token IS '围栏令牌：Redis全局锁单调递增令牌，状态推进UPDATE携带 fence_token <= newToken 条件，防止锁过期/异步复制后旧持有者覆盖新数据';

ALTER TABLE t_refund_order ADD goods_disposition VARCHAR(20);
COMMENT ON COLUMN t_refund_order.goods_disposition IS '已发货退款商品去向：LOST-商品丢失/无法回收，RECOVERED-商品已全部回收';

ALTER TABLE t_bill_reconcile_discrepancy ADD local_biz_no VARCHAR(50);
ALTER TABLE t_bill_reconcile_discrepancy ADD local_ledger_no VARCHAR(64);
ALTER TABLE t_bill_reconcile_discrepancy ADD local_serial_no VARCHAR(64);
COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_biz_no IS '平台侧业务单号：支付为订单号，退款为退款单号';
COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_ledger_no IS '平台账本单号：支付为payment_no，退款为refund_no';
COMMENT ON COLUMN t_bill_reconcile_discrepancy.local_serial_no IS '平台记录的渠道流水号：支付为channel_order_no；退款当前可为空';

CREATE INDEX idx_payment_order_channel_status_paid_time
ON t_payment_order(channel, status, paid_time);
CREATE INDEX idx_refund_order_status_success_time
ON t_refund_order(status, success_time);
CREATE INDEX idx_shipment_status_delivered_time
ON t_order_shipment(status, delivered_time);
```

三个 `local_*` 字段用于差异单同时保留渠道侧与平台侧凭证；支付/退款组合索引用于按 `Asia/Shanghai` 账单日扫描支付成功时间/退款成功时间；`idx_shipment_status_delivered_time` 用于送达超时自动确认收货候选扫描；`t_refund_info.fence_token` 用于渠道退款状态推进的围栏 CAS。已经存在的对象不要重复执行对应 DDL。全新数据库直接执行最新 `backend/env/sql/dm8/schema.sql`。
