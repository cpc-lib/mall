# 秒杀异步下单规格（seckill-async-order）

## 1. 背景与目标

当前秒杀为同步链路：`POST /api/seckill/activities/{activityId}/orders` → `SeckillServiceImpl.placeSeckillOrder` 在请求线程内完成「Redis Lua 预扣 → 远程商品预占 → DB CAS 扣秒杀配额 → 落单」，高并发时打满 Feign/DM8 连接池。

目标：Redis 层完成限购与配额预扣后立即返回「排队中」，由 `mall-order-service` 的 MQ 消费者异步建单，前端轮询结果。保留现有 Redis 预扣与防超卖闸门。

## 2. 现状

- 预扣：`SeckillQuotaGate.tryPreDeduct(activityId, userId, qty, limit)`，实现 `RedisSeckillQuotaGate`（Lua 原子限购+扣配额），返回 `PreDeductResult`（OK/OUT_OF_STOCK/OVER_LIMIT/NOT_WARMED_UP）。
- 建单：`SeckillServiceImpl.placeSeckillOrder` 内部完成商品预占、DB CAS 扣配额、落单、发关单延迟消息（`OrderCloseMessageService`）。
- 入口：`SeckillController`（`/api/seckill`），返回 `OrderDetailVO`。

## 3. 目标流程

```text
POST /api/seckill/activities/{activityId}/orders
  → 生成 requestId（服务端 UUID）
  → Redis Lua 预扣（保留）
  → 预扣失败：同步返回 FAILED + 原因（不投递）
  → 预扣成功：写结果状态 QUEUED 到 Redis（key: seckill:order:result:{requestId}）
  → 发 MQ seckill.order.create（携带 requestId/userId/activityId/请求明细）
  → 立即返回 { requestId, status: QUEUED }

SeckillOrderCreateConsumer（mall-order-service）
  → 消费消息，按 requestId 幂等（t_consumer_dedupe）
  → 执行原建单逻辑（商品预占 + DB CAS 扣配额 + 落单 + 关单延迟消息）
  → 成功：结果置 SUCCESS + orderNo
  → 失败：结果置 FAILED + reason，并回补 Redis 预扣与 DB 配额
  → basicAck

GET /api/seckill/order-result/{requestId}
  → 返回 { status: QUEUED|SUCCESS|FAILED, orderNo?, reason? }
```

## 4. 功能需求

- FR-1：`placeSeckillOrder` 拆为「同步预扣 + 投递」与「异步建单」两部分；同步入口不再返回 `OrderDetailVO`，返回 `SeckillOrderAcceptedVO{requestId, status}`。
- FR-2：新增 MQ 拓扑 `seckill.order.exchange` / `seckill.order.create.queue` / `seckill.order.failure.exchange` / failure + parking，MANUAL ACK + Spring Retry + DLQ，与现有支付事件拓扑风格一致。
- FR-3：消费者幂等：以 `requestId` 作为幂等锚（`t_consumer_dedupe(consumer, requestId)` 或等价唯一约束），重复投递不得重复建单。
- FR-4：结果状态存 Redis，TTL 不低于订单超时时间（默认 3 分钟）+ 缓冲；查询接口按 `requestId` + 当前用户校验归属。
- FR-5：失败回补：建单失败时释放 Redis 预扣配额与 DB 秒杀配额，保证配额不被吞。
- FR-6：`restoreQuotaOnOrderClose` 逻辑不变，关单仍回补。
- FR-7：前端 user-ui 秒杀下单改为「提交 → 轮询结果 → 跳订单详情」，轮询上限与提示友好。

## 5. 验收标准

- AC-1：秒杀接口预扣成功后在毫秒级返回 `QUEUED`，不执行商品预占与落单。
- AC-2：并发压测零超卖，预扣失败被 Redis 层拦截且不投递 MQ。
- AC-3：同一 `requestId` 重复消费只建一单。
- AC-4：建单失败时 Redis 与 DB 配额均回补，可再次购买。
- AC-5：结果查询能返回 SUCCESS/orderNo、FAILED/reason，且不可越权查询他人 requestId。

## 6. 影响面

- 模块：`mall-order-service`（Service/MQ/Controller/拓扑）、`user-ui`（秒杀页）、`mall-gateway`（若有秒杀路由限制）。
- 契约：`POST /api/seckill/activities/{activityId}/orders` 响应结构变更（设计变更，需前端同步）；新增结果查询接口。
- 配置：新增队列参数与 `seckill.*` 配置键；RabbitMQ 拓扑需在运维文档登记。
- 数据：无 schema 变更（幂等复用 `t_consumer_dedupe`）。

## 7. 回滚

- 保留原 `doPlaceSeckillOrder` 完整实现，入口切回同步调用即可恢复旧行为。
- 新增 MQ 拓扑与消费者默认随开关 `seckill.async-order.enabled` 启用；关闭时走同步兼容分支。
