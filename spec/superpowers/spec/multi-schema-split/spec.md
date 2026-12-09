# 规格：DM8 同实例多 Schema 拆分

## 背景与目标

7 个领域服务原先共用 DM8 `SYSDBA` schema，数据库层没有限界上下文边界。目标是在**同一 DM8 实例**内按上下文建立独立 schema 与独立数据库账号，使每个服务只能读写本域对象；不拆独立实例，不做跨 schema 授权或视图（已核对无跨域直读）。

## 表归属

| Schema | 归属表 |
|---|---|
| `MALL_USER` | `t_user`、`t_password_reset_request`、`t_region`、`t_shipping_address` |
| `MALL_CART` | `t_cart_item` |
| `MALL_PRODUCT` | `t_product_spu`、`t_product_spu_attr`、`t_product_spec_group`、`t_product_spec_value`、`t_product`、`t_inventory_reservation`、`t_inventory_transaction`、`t_stock_import` |
| `MALL_ORDER` | `t_order_info`、`t_order_item`、`t_order_shipment`、`t_order_request`、`t_coupon_template`、`t_user_coupon`、`t_coupon_notification`、`t_seckill_activity`、`t_seckill_order`、`t_sales_daily_stat`、`t_product_sales_daily_stat`、`seata_state_machine_def/inst/state_inst` |
| `MALL_PAYMENT` | `t_payment_channel`、`t_payment_app`、`t_payment_info`、`t_payment_order`、`t_payment_deal` |
| `MALL_REFUND` | `t_refund_info`、`t_refund_order`、`t_refund_item` |
| `MALL_BILL` | `t_bill_import`、`t_bill_record`、`t_bill_reconcile_discrepancy`、`t_payout`、`t_payout_reconcile_discrepancy` |
| 每域各一份 | `t_local_message`、`t_consumer_dedupe` |
| `SYSDBA` | Seata TC `global_table`、`branch_table`、`lock_table`、`distributed_lock`（TC 以 DB 模式启动需要），以及遗留对象清理 |

## 验收标准

1. `schema.sql` 单文件仍可重复执行，带 `-- @@schema` 归属与 `-- @@seed` 种子标记；`SYSDBA` 分组只清理遗留对象与维护 TC 表。
2. `init-dm8-sql.sh` 可完成全新库初始化：自动创建 7 个账号、按标记 `SET SCHEMA`、校验必需表。
3. `init-it-db.ps1` 仍在单 schema `MALL_IT` 初始化，20 条 `db-it` 用例不变。
4. 7 个服务数据源使用独立 `DM_<域>_SCHEMA/USER/PASSWORD`，未设置密码时回退 `DM_PASSWORD`；BFF/网关不连库。
5. 迁移脚本支持备份、预检、结构、IDENTITY 全量复制、校验与报告；可重复执行。
6. 依赖 `t_local_message`/`t_consumer_dedupe` 的 Outbox 与消费去重在各域 schema 内自洽，不跨 schema。
7. 迁移后 10 个服务健康检查 UP，端到端冒烟通过；回滚可恢复旧配置回到 `SYSDBA`。

## 不在本轮范围

- 拆分独立 DM8 实例。
- 跨 schema 只读授权/视图。
- 重写/回填历史 Outbox、去重与 Saga 历史实例数据。
