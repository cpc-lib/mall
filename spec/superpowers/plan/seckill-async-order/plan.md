# 秒杀异步下单实施计划（seckill-async-order）

> 配套规格：[spec.md](../../spec/seckill-async-order/spec.md)。按顺序执行，每步验证后再进入下一步。

## Task 1 抽出同步建单核心

- 将 `SeckillServiceImpl.placeSeckillOrder` 中「商品预占 → DB CAS 扣配额 → 落单 → 关单延迟消息」抽为包级方法 `doCreateSeckillOrder(userId, activityId, request)`，行为与返回 `OrderDetailVO` 保持不变。
- 验证：编译通过，现有秒杀单测/行为不变。

## Task 2 同步入口改为预扣 + 投递

- `placeSeckillOrder` 改为：生成 `requestId` → `tryPreDeduct` → 失败直接抛/返回失败 → 成功写 Redis `seckill:order:result:{requestId}=QUEUED` → 发 MQ → 返回 `SeckillOrderAcceptedVO`。
- 用 `seckill.async-order.enabled`（默认 true）控制；关闭时回退同步 `doCreateSeckillOrder`，保证回滚。
- 验证：同步分支与异步分支均可编译；关闭开关时行为同旧版。

## Task 3 MQ 拓扑与消费者

- 新增 `SeckillOrderRabbitConfig`（exchange/queue/failure/parking，MANUAL ACK + DLX，风格对齐支付事件拓扑）。
- 新增 `SeckillOrderCreateConsumer`：解析消息 → `requestId` 幂等 → `doCreateSeckillOrder` → 成功写 SUCCESS/orderNo，失败写 FAILED/reason 并回补配额 → `basicAck`。
- 验证：拓扑声明与消费方法存在；异常上抛交 Spring Retry。

## Task 4 结果查询接口

- `GET /api/seckill/order-result/{requestId}`，校验归属当前用户，返回状态与 orderNo/reason。
- 验证：越权返回 403/错误；不存在返回明确状态。

## Task 5 前端轮询

- `user-ui` 秒杀页：提交后拿 `requestId` 轮询结果接口（间隔 500ms、上限约 10 次），SUCCESS 跳订单详情，FAILED 提示原因，超时提示稍后到订单列表查看。
- 验证：`npm run test:logic` 与 `npm run build`。

## Task 6 文档与回归

- 更新 README §15（秒杀链路、MQ 拓扑）、AGENTS.md §6 拓扑与 §5 相关表述、RABBITMQ_OPERATIONS.md 队列表。
- `mvn clean test` 全量通过；两前端构建通过。
- 更新 HANDOFF.md / ISSUE.md。

## 验收映射

- AC-1/AC-2 → Task 2；AC-3 → Task 3；AC-4 → Task 3；AC-5 → Task 4；前端 → Task 5。
