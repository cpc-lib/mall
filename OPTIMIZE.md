# 电商商城平台架构与产品优化路线图（OPTIMIZE）

> 基于当前代码库基线（21 个 Maven 模块、8 个限界上下文、DM8 + Redisson + RabbitMQ + Seata Saga、Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信多渠道支付与对账、秒杀与优惠券、销售统计），按业务风险与投入产出比分为 **P0 / P1 / P2** 三个优先级整理优化项，作为后续迭代的架构与需求输入。
>
> 状态图例：`✅ 已落地`（目标方案完整实现）、`◐ 部分落地`（核心能力已实现，存在正文「落地差异」所列缺口）、`⬜ 未落地`。
>
> **最近核对（2026-12-09，按代码库实际状态）**：✅ 6 项（#2 / #3 / #5 / #6 / #8 / #9）、◐ 4 项（#1 / #4 / #7 / #10）、⬜ 0 项。此前 4 项的 ✅ 标记已按目标方案完整度降级为 ◐。

---

## P0：高并发与安全底线（上线前优先补齐）

### 1. 秒杀链路抗热点与异步削峰（◐ 部分落地：Redis Lua 原子预扣 + MQ 异步建单 + 网关 Redis 三维令牌桶与熔断已落地，真实压测未验收）

- **现状**：`SeckillServiceImpl.placeSeckillOrder` 在同步请求内串行执行「Redis 分布式锁 → 远程调 `product-service` 预占库存 → DB CAS 扣秒杀配额 → 落单」。高并发场景下容易打满 DM8 连接池与 OpenFeign 线程池。
- **目标方案**：
  - 活动开始前将秒杀配额预热至 Redis，抢购入口通过 **Redis Lua 脚本原子完成「限购 Set 校验 + 秒杀配额预扣」**，在内存层拦截 99% 无效流量。
  - 预扣成功后发送 RabbitMQ 秒杀下单消息，由 `mall-order-service` 消费者异步创建订单并预占真实 SKU 库存；前端通过轮询或 SSE 获取下单结果。
  - 在 `mall-gateway` 增加基于 Redis/Sentinel 的令牌桶限流（按 `userId` / `IP` / `activityId` 三级限流）与熔断降级。
- **涉及模块**：`mall-gateway`、`mall-order-service`、`user-ui`
- **验收标准**：压测下秒杀接口 P99 < 150ms、零超卖、超过限购与库存耗尽请求在 Redis 层直接拦截不打穿 DB。
- **落地说明**：`RedisSeckillQuotaGate` 完成 Lua 原子「限购 + 配额预扣」；`seckill.order.create.queue` 异步建单，`requestId` 幂等并支持结果轮询，`seckill.async-order.enabled=false` 可回退同步；`mall-gateway` 使用 `RequestRateLimiter + RedisRateLimiter` 对秒杀下单与领券完成 IP、登录用户（本地校验 Access Token 签名解析 `uid`，无效时跳过用户维度）与活动/资源三维 Redis Lua 令牌桶限流，三个独立限流器支持多实例共享计数，阈值沿用 `mall.rate-limit.max-requests-per-*-per-second`。两条热点写路由已接入 Resilience4j 熔断、5 秒超时与统一 503 JSON 回退；三维跨实例 429、限流总开关与熔断打开均已通过真实运行验证。
  **落地差异**：P99 < 150ms、压测下零超卖与无效流量不打穿 DB 尚未做真实压测验证。

### 2. 内部 `/internal/**` 服务间鉴权与防绕过（✅ 已落地：HMAC-SHA256 签名 + ±60s 防重放）

- **现状**：`/internal/**` 仅依赖网关不暴露路径做网络层隔离，缺少独立的服务间认证与防重放机制。
- **目标方案**：
  - 在 `mall-remote` 的 Feign 请求拦截器中统一注入内部调用签名头（如 `X-Internal-Service`、`X-Internal-Timestamp`、`X-Internal-Sign`，基于共享密钥 HMAC-SHA256 或 mTLS）。
  - 在各领域服务入口拦截器强制校验 `/internal/**` 签名与时间窗（如 ±60 秒），拒绝无签名或过期请求。
- **涉及模块**：`mall-remote`、`mall-common`、全部 7 个领域服务
- **验收标准**：未携带合法内部签名的 `/internal/**` 请求统一返回 `401/403`，正常服务间 Feign 调用零感知通过。

### 3. 支付渠道密钥落库加密（✅ 已落地：AES-256-GCM + key_version + 双版本解密 + 平滑轮换脚本）

- **现状**：`t_payment_channel` 中 `stripe_secret_key`、`stripe_webhook_secret`、`paypal_client_secret`、`private_key` 等凭据在管理端接口已做 `******` 掩码，但在 DM8 中仍以明文存储。
- **目标方案**：
  - 引入 AES-256-GCM 字段级加密，主密钥通过环境变量 / KMS 注入，数据库仅存密文与 `key_version`。
  - 支持主密钥平滑轮换脚本与脱敏审计日志。
- **涉及模块**：`mall-payment-service`、`backend/env/sql/dm8/schema.sql`
- **验收标准**：数据库中无明文商户私钥/Secret Key，运行期加载与管理端编辑掩码行为保持兼容。
- **落地说明**：`SecretCipher` 支持当前/上一代双密钥与 `ENC:v{n}:` 密文前缀；`t_payment_channel` 新增 `key_version`，读取时按版本选择密钥，历史明文与 `ENC:v1:` 保持兼容；`PaymentChannelService.rotateSecrets()` + `POST /api/payment-channel/rotate-secrets` + `backend/scripts/rotate-payment-secrets.ps1` 可按批重加密存量行并推进版本。存量库需先 `ALTER TABLE t_payment_channel ADD key_version INT DEFAULT 0 NOT NULL`。

---

## P1：跨境资金与对账闭环

### 4. 多币种与汇率快照支持（◐ 部分落地：账单导入/对账已按币种处理，订单与统计链路仍未完整按币种分组/折算）

- **现状**：订单与商品金额以单一整数“分”存储，接入 Stripe（支持 `cny`/`usd` 等）与 PayPal（默认 `USD`）后，跨币种交易在销售统计、退款和对账汇总中存在混币种直接相加风险。
- **目标方案**：
  - 在 `t_order_info`、`t_payment_order`、`t_refund_order`、`t_bill_record` 增加 `currency`（ISO 4217）与 `exchange_rate` 快照字段。
  - 销售统计与对账汇总支持按币种分组展示，或按基准币种折算并单独列出汇损项。
- **涉及模块**：`mall-api-order`、`mall-api-payment`、`mall-order-service`、`mall-payment-service`、`mall-bill-service`、`admin-ui`
- **验收标准**：不同币种订单不再直接混算净额，退款严格按原支付币种原路退回。
- **落地说明**：`ChannelBillRecordDTO` 增加 `currency`，渠道拉单按渠道配置写入真实币种（Stripe 渠道配置、PayPal 默认 `USD`、支付宝/微信 `CNY`）；账单记录不再硬编码 `CNY`，拉单与对账遇到同批次多币种直接拒绝，批次汇总与 VO/管理端汇总表暴露 `currency`。无汇率数据源，不做跨币种折算，以“单批次单币种”保证净额不混算。
- **落地差异**：订单、支付、退款与销售统计链路仍按整数“分”单币种建模，未实现按币种分组展示或基准币种折算与汇损项；接入多币种订单前仍需补齐订单/统计侧币种口径。

### 5. 多渠道定时自动拉单对账与差异告警（✅ 已落地：T+1 定时任务〔默认关闭〕+ 手动批量 + Webhook 告警 + 资金/结算账核对）

- **现状**：多渠道拉单（Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信）目前需管理员在后台手动触发；对账异常缺少主动通知。
- **目标方案**：
  - 在 `mall-bill-service` 增加每日凌晨定时任务（如 `Asia/Shanghai` T+1 03:00），自动遍历启用渠道拉取前一日账单并对账（分布式锁防多实例重复执行）。
  - 当出现 `balanced=false` 或 `OPEN` 差异时，通过统一告警通道（Webhook：钉钉 / 企微 / 飞书 / 邮件）推送批次摘要与差异明细链接。
  - 独立建立 **资金/结算账（Payout + 渠道手续费）** 核对视图，与交易账严格分离。
- **涉及模块**：`mall-bill-service`、`admin-ui`
- **验收标准**：T+1 自动完成全启用渠道对账，异常批次 5 分钟内触发告警，重复执行保持幂等。
- **落地说明**：`DailyAutoReconcileScheduler` 为 `@ConditionalOnProperty(mall.reconcile.auto-pull.enabled=true)` 条件开启，**默认关闭**；开启时由该类自身 `@EnableScheduling` 生效（bill-service 主类不开启计划任务）。不平账告警已通过 `WebhookReconcileAlertAdapter` 落地。资金/结算账新增 `t_payout`、`t_payout_reconcile_discrepancy` 与 `t_bill_record.fee_amount`，`PayoutLedgerService` 独立核对“交易账预期净额（支付-退款-手续费） vs 渠道实际结算净额”，差异自动开单/核销，管理端对账页提供“结算账”抽屉。
  **落地差异**：Payout 目前由管理端人工登记（按渠道结算单号幂等），尚未接入渠道 Payout API 自动拉取；T+1 任务仍默认关闭，需显式开启。

### 6. Stripe / PayPal 退款 Webhook 实时闭环（✅ 已落地：全渠道支付与退款 Webhook 统一收口 `mall-payment-service` → Outbox → RabbitMQ `REFUND_CHANNEL_NOTIFIED` → `mall-refund-service` 幂等消费）

- **现状**：Stripe 与 PayPal 支付成功已有 Webhook，退款终态目前依赖 `RefundStatusSyncScheduler` 定时轮询同步。
- **目标方案**：
  - 在 `StripePayController` 增加 `refund.updated` / `charge.refund.updated` 处理，在 `PayPalPayController` 增加 `PAYMENT.CAPTURE.REFUNDED` 处理。
  - 验签通过后通过 Outbox/MQ 通知 `mall-refund-service` 幂等推进退款单状态，缩短用户退款到账感知延迟。
- **涉及模块**：`mall-payment-service`、`mall-refund-service`
- **验收标准**：渠道退款终态在数秒内自动回写本地退款单，定时轮询任务继续作为最终一致性兜底。

---

## P2：架构演进、运营体验与工程质量

### 7. 销售统计读模型（CQRS 宽表）与分库演进（◐ 部分落地：CQRS 日聚合与同实例多 schema 已落地，独立实例与压测未做）

- **现状**：7 个领域服务已在同一 DM8 实例内使用独立 schema；`SalesStatsMapper` 直接在交易主表 `t_order_info` / `t_order_item` 上执行聚合查询，数据量增长后会影响下单主链路性能。
- **目标方案**：
  - 新增日/月统计汇总表（`t_sales_daily_stat`、`t_product_sales_daily_stat`），通过消费 `PAYMENT_SUCCEEDED` / 退款成功事件或定时增量汇总维护，管理端报表改为查询聚合读表。
  - 按限界上下文逐步拆分独立 DM8 schema/实例，彻底消除物理层跨库耦合。
- **涉及模块**：`mall-order-service`、`backend/env/sql/dm8/schema.sql`
- **验收标准**：百万级订单数据下销售统计接口响应 < 200ms，不阻塞交易写链路。
- **落地差异**：`t_sales_daily_stat` / `t_product_sales_daily_stat` 与定时/手动刷新已落地；7 个领域服务已在同一 DM8 实例内使用独立 schema/账号（`MALL_USER/CART/PRODUCT/ORDER/PAYMENT/REFUND/BILL`），并完成本地迁移、冒烟与回滚演练；仍未拆分独立 DM8 实例，百万级数据下的 200ms 目标也未做压测。

### 8. 优惠券与秒杀运营能力深化（✅ 已落地：适用范围、秒杀库存校验/追加、到期站内提醒与订单优惠展示）

- **现状**：已支持全场满减/折扣券与单品秒杀，尚未支持指定商品/品类适用范围、叠加规则、以及创建秒杀时的 SKU 可用库存上限校验。
- **目标方案**：
  - 优惠券模板增加 `scope_type`（全场 / 指定 SPU / 指定品类）与 `scope_ids`；支持过期前站内提醒。
  - 创建秒杀活动时校验 `seckill_stock <= product.available_stock`，并支持活动进行中动态追加配额。
  - 订单列表与详情页显式展示优惠券名称与抵扣金额。
- **涉及模块**：`mall-order-service`、`admin-ui`、`user-ui`
- **验收标准**：优惠券按适用范围精确计算可抵扣商品行，秒杀配额不超出物理可用库存。
- **落地说明**：`scope_type` 支持 `ALL` / `PRODUCT` / `CATEGORY`（按 SPU 品类名称匹配，依赖运营维护品类数据）；秒杀物理库存校验与动态追加配额已落地。订单服务通过 `CouponExpiryNoticeScheduler` 在分布式锁内扫描未来 24 小时到期的未使用券，`t_coupon_notification.user_coupon_id` 唯一键与 DM8 `MERGE` 保证一券一提醒；用户端全站消息铃提供未读数、最近消息和已读能力，订单列表/详情展示券名与抵扣金额，列表按页批量装配券名以避免 N+1。

### 9. 管理端经营驾驶舱与前端首屏性能（✅ 已落地：默认首页 `/admin/dashboard` 经营驾驶舱 + Vite 分包优化）

- **现状**：管理端默认首页为 `/admin/orders`；`user-ui` 与 `admin-ui` 的 `vendor-antd` chunk 体积偏大（700KB ~ 1MB）。
- **目标方案**：
  - 将管理端默认入口升级为 **经营驾驶舱**，聚合当日/本月净收入、成交率/退单率/坏单率，以及待发货订单、待审退款、未处理对账差异的快捷待办入口。
  - 优化 Vite 分包策略与路由级懒加载，压低首屏 JS 体积。
- **涉及模块**：`admin-ui`、`user-ui`
- **验收标准**：管理端首屏展示核心经营指标与待办数，单 chunk 体积控制在合理阈值内。

### 10. 数据库集成测试与端到端冒烟回归（◐ 部分落地：Mapper XML 冒烟 + DM8 库存 IT 骨架已落地，覆盖与 CI 闭环不足）

- **现状**：当前 148 条后端测试均为纯单测与 ArchUnit，未覆盖 MyBatis XML 在真实数据库中的 SQL 语法、索引与唯一约束行为。
- **目标方案**：
  - 补充仓储层 SQL 冒烟测试（覆盖 `SalesStatsMapper.xml`、`CouponMapper.xml`、`SeckillMapper.xml`、核心 CAS 语句）。
  - 编写一键端到端冒烟脚本，自动化验证「领券 → 下单 → Stripe/PayPal 回调 → 发货 → 退款 → 多渠道拉单对账 → 销售统计」完整闭环。
- **涉及模块**：`backend/`、`.github/workflows/ci.yml`
- **验收标准**：PR 阶段可自动发现 SQL 方言/字段映射错误，核心交易闭环具备可重复执行的冒烟回归能力。
- **落地差异**：后端测试基线已升至 **216 条**；`OrderMapperXmlSmokeTest` 随 `mvn clean test` 在 CI 执行（解析全部 mapper XML、禁用 MySQL 专有语法、校验核心 statement）。已新增 `db-it` Failsafe profile（默认不执行）与独立 `MALL_IT` schema（需 `MALL_IT_DB_*` 环境变量），真实 DM8 用例共 **20 条**：`ProductStockMapperIT` 4 条（库存 CAS/回滚/幂等键），`CouponMapperIT` 5 条（配额 CAS 不超发、核销与归还状态流转、到期候选排除已提醒）、`CouponNotificationMapperIT` 3 条（MERGE 一券一条、未读计数、按用户隔离已读与分页）、`SeckillMapperIT` 4 条（配额 CAS 不超卖、取消回补、追加配额、限购查询）、`SalesStatsMapperIT` 4 条（总览/月度/渠道币种/SKU 聚合）。`mvn verify -Pdb-it` 通过 20/20，默认 `mvn test` 不加载。`backend/scripts/e2e-smoke.ps1` 已去 SKIP 化（自动注册/地址/选品/领券，`-Strict` 下 SKIP 即失败），并由 Windows 计划任务每日 02:30 夜间执行；仍 **未进 CI**（CI 无 DM8/Redis/RabbitMQ/Nacos），渠道回调仍以管理员标记支付替代真实签名。
