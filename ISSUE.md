# ISSUE

> 遗留问题、已知风险与待办。开工前请先读本文件、`HANDOFF.md`、`OPTIMIZE.md`。已解决问题请标注并保留记录。

## 待处理

### OPTIMIZE 缺口待办（2026-12-09 按代码核对）

- [x] **[P1] 秒杀网关 Redis 三维令牌桶与熔断降级（OPTIMIZE #1）**：已删除进程内 `RateLimitGlobalFilter`，改用 `RequestRateLimiter + RedisRateLimiter`，IP / userId / activityId 使用三个独立限流器，避免同一路由的 `redis-rate-limiter.*` 参数互相覆盖；阈值沿用 `mall.rate-limit.max-requests-per-*-per-second`，总开关关闭时三维均跳过 Redis。秒杀下单与领券已接入 Resilience4j 熔断（20 次窗口、至少 10 次、失败率 50%、5 秒超时、打开 10 秒）与统一 503 JSON 回退。真实运行验证：IP=1 第二次 429；同一用户跨两个实例第二次 429；活动容量=2 时跨实例第三次 429；关闭限流后无 `X-RateLimit-*`；故障下游前 10 次进入 503 回退、后续 2 次被熔断器拒绝。
- [ ] **[P1] 秒杀链路真实压测验收（OPTIMIZE #1）**：Redis 三维令牌桶与熔断已完成，但 **P99 < 150ms、压测下零超卖与无效流量不打穿 DB 尚未通过真实压测证明**；需在目标环境准备压测数据与监控后单独验收，不得以单测或单次冒烟代替。
- [x] **[P1] 支付凭据 `key_version` 与主密钥轮换（OPTIMIZE #3）**：`SecretCipher` 支持多版本密钥与 `ENC:v{n}:` 密文前缀，`t_payment_channel` 新增 `key_version`，`PaymentChannelService.rotateSecrets()` + `POST /api/payment-channel/rotate-secrets` + `backend/scripts/rotate-payment-secrets.ps1` 支持存量行平滑重加密。存量库需先执行 `ALTER TABLE t_payment_channel ADD key_version INT DEFAULT 0 NOT NULL`。
- [x] **[P1] 账单导入与对账多币种（OPTIMIZE #4）**：`ChannelBillRecordDTO` 增加 `currency`，Stripe 按渠道配置、PayPal 默认 `USD`、支付宝/微信 `CNY`；账单记录使用真实币种，拉单与对账遇到同批次多币种直接拒绝，批次汇总与 VO/管理端汇总表暴露币种；无汇率源，不做跨币种折算，靠单批次单币种保证净额不混算。
- [x] **[P1] 资金/结算账核对视图（OPTIMIZE #5）**：新增 `t_payout`、`t_payout_reconcile_discrepancy`、`t_bill_record.fee_amount`；`PayoutLedgerService` 提供 Payout 登记（渠道结算单号幂等）、结算账汇总（支付-退款-手续费 vs 实际结算净额）、差异自动开单/差额消除自动核销与人工处理；`PayoutLedgerController`（`/api/reconciliation/payouts/**`）+ 管理端对账页“结算账”抽屉。当前 Payout 由人工登记，渠道 Payout API 自动拉取未接入。
- [x] **[P2] 按限界上下文拆分 DM8 schema/实例（OPTIMIZE #7）**：已在同一 DM8 实例内为 7 个领域服务建立独立 schema 与独立账号（`MALL_USER/CART/PRODUCT/ORDER/PAYMENT/REFUND/BILL`），`schema.sql` 以 `-- @@schema` 标记归属、`-- @@seed` 标记种子；新增建号脚本与迁移/校验脚本。本地演练：备份 → 迁移 36 张源表 3717 行（行数、库存四桶、支付成交唯一、退款不超付、IDENTITY 接续全部通过）→ 发布 Nacos → 10 个服务健康 UP 且只以各自 `MALL_*` 账号连库 → `e2e-smoke.ps1 -Strict` 16 步全 PASS → 回滚到 `SYSDBA` 验证 UP → 再切回多 schema。拆分独立 DM8 实例仍作为后续阶段。
- [x] **[P2] 优惠券过期提醒与订单侧展示（OPTIMIZE #8）**：新增 `t_coupon_notification`，订单服务每 5 分钟在分布式锁内扫描未来 24 小时到期的未使用券，以 `user_coupon_id` 唯一键和 DM8 `MERGE` 保证一券一提醒、单条失败不阻断整批；新增全站消息铃、未读数、最近消息与已读 API，订单列表/详情批量装配券名并展示抵扣金额。新增 `CouponNotificationServiceImplTest` 4 条、`CheckoutServiceImplTest` 2 条；后端 216 条与 `user-ui` 20 条逻辑测试、生产构建通过。本地 DM8 已补建通知表并实测两次 `MERGE` 仅保留 1 条；其它存量环境需按 `schema.sql` 补建表，订单服务重建重启后生效。
- [x] **[P2] DB 集成测试扩容（OPTIMIZE #10）**：`mall-order-service` 新增 `Dm8OrderItSupport` 与 4 组 IT：`CouponMapperIT`（领券配额 CAS 不超发、核销仅 UNUSED→USED、到期候选排除已提醒）、`CouponNotificationMapperIT`（MERGE 一券一条、未读计数、按用户隔离已读、分页排序）、`SeckillMapperIT`（配额 CAS 不超卖、取消回补与 sold_count 归零、追加配额、限购查询）、`SalesStatsMapperIT`（总览/月度/渠道币种分组/SKU 聚合与关键词过滤）。连同 `ProductStockMapperIT` 共 20 条真实 DM8 用例，`mvn verify -Pdb-it` 全部通过且默认 `mvn test` 不加载（surefire 216 条不含 IT）。执行仍为可选、需真实 DM8 与 `MALL_IT_DB_*` 环境变量；CI/夜间流水线接入仍由下方“E2E 进入 CI”单独跟踪。
- [x] **[P2] E2E 进入 CI 流水线（OPTIMIZE #10）**：新增 `.github/workflows/e2e-self-hosted.yml`（`workflow_dispatch`，`[self-hosted, windows]`），复用 runner 常驻服务与 docker-compose 中间件，可选 `rebuild` 重新打包重启，健康等待后执行 `e2e-nightly.ps1 -Strict` 并上传日志 artifact；README 已补充使用方式。GitHub 托管 runner 仍不承载（DM8 驱动/Nacos 达梦插件未入库、内存超限），首次实跑需仓库配置 self-hosted runner 与 `MALL_ADMIN_PASSWORD` secret 后确认。夜间 Windows 计划任务保留作为本机兜底。

- [x] **order-service 本地启动受 Seata 注册地址阻塞**：已解决。Seata 通过 Nacos 注册容器 IP `172.19.0.6:8091`，客户端 Netty RM 注册 30s 超时；改用 file registry 直连宿主机映射端口：启动参数 `--seata.registry.type=file --seata.service.grouplist.default=127.0.0.1:8091`。`docker-compose.yml` 保持原样（`SEATA_IP`/entrypoint 尝试无效，已回退）。
- [x] **管理员明文密码缺失**：已确认 `admin / Admin@123456`（DB 中 hash/salt 与 `schema.sql` 种子一致，且已登录验证）；`e2e-smoke.ps1 -AdminPassword 'Admin@123456'` 可跑管理端链路。

- [x] **秒杀异步链路端到端验证**：已在真实 RabbitMQ/Redis/DM8 环境完成验证，脚本沉淀为 `backend/scripts/seckill-async-verify.ps1`（需 `DM_SYSDBA_PWD`）。场景 A（10 项断言）：异步受理 QUEUED → 轮询 SUCCESS → 订单/秒杀记录落库、DB 与 Redis 配额各扣 1、`t_consumer_dedupe` 记录 requestId、建单队列与失败队列为空；场景 B（8 项断言）：DB 配额置 0 制造业务拒绝，结果 FAILED（"秒杀库存不足，已抢光"）、Redis 预扣回补为 1、无秒杀订单、DB 配额不二次回补、去重仍记录、失败队列为空。18 项断言全部通过；重复投递去重由消费者 `isConsumed` 单测与去重表落库佐证。
- [ ] **CATEGORY 券依赖 SPU 品类完整**：结算按 spuId 批量取 `ProductSpu.categoryName`，品类为空时该券不命中；需运营保证品类维护，且每次用券多一次批量远程调用。
- [x] **e2e 冒烟不进 CI**：已改为本机 Windows 计划任务夜间自动执行（2026-12-09）。新增 `backend/scripts/e2e-nightly.ps1`（`-Strict` 冒烟 + 日志 `backend/logs/e2e-nightly-*.log` + 退出码，默认对账昨日 STRIPE 账单）与 `register-nightly-e2e.ps1`（每日 02:30，需管理员权限；密码存 HKCU `MALL_ADMIN_PASSWORD`）。`e2e-smoke.ps1` 第 15 步对“同渠道同账单日已导入”按幂等成功处理，避免夜间重跑失败。GitHub 托管 runner 不承载：DM8 驱动/Nacos 达梦插件未入库，10 个 JVM + 中间件超出 7GB 内存。
- [ ] **外部真实渠道回调未验证**：退款 Webhook 链路已于 2026-12-07 用本地生成的 Stripe 合法签名完成端到端验证（见已解决）；PayPal（官方验签 API）、微信（需商户私钥 + 平台证书）、YunGouOS（需商户号 + 密钥）仍缺真实凭据，接入真实商户后需补验各渠道原始报文。
- [ ] **Stripe 本地 Webhook 依赖 CLI 常驻**：当前由 `stripe listen`（PID 32708，日志 `backend/logs/stripe-listen.out.log`）转发到 `/api/stripe-pay/webhook`；进程退出后回调不再到达，重启 CLI 若生成新的 `whsec_` 需重新写入渠道（后台保存或 `PUT /api/payment-channel/{id}`）。生产环境应改用 Stripe Dashboard Webhook 端点。
- [ ] **第 15 步渠道拉单对账仍缺 PayPal/微信/支付宝凭据**：Stripe 已用 `sk_test` 完成真实拉单验证（本地日期下 16 步严格冒烟通过）；PayPal/微信/支付宝仍无凭据，保持 SKIP。验证方式：`-ReconcileChannel STRIPE -ReconcileDate yyyy-MM-dd`。

## 已解决

- [x] **重复下单幂等缺口（2026-12-09）**：`CheckoutSagaService` 在 Saga 成功后读取详情失败会被标 `FAILED`，同 key 重试会再建一单；前端每次点击都生成新 `Idempotency-Key`，响应丢失后重试也会重复下单。已新增 `OrderCreatedException` 把“已建单”推进 `SUCCESS`，`markSuccess` 失败重试一次并告警；前端按结算意图指纹在 `sessionStorage` 复用幂等键、成功后清理；存储被禁用或抛 `SecurityError` 时降级为页面内存并镜像，不阻断下单。新增后端单测 12 条、前端逻辑测试 7 条，全量回归通过。

- [x] **Stripe 退款列表展开参数错误（2026-12-09）**：`StripeChannelGatewayImpl.listRefundsByTimeRange` 对 `/v1/refunds` 使用 `expand[]=payment_intent`，被 Stripe 拒绝（要求列表项使用 `data.` 前缀），导致 e2e 第 15 步失败。已改为 `expand[]=data.payment_intent`；支付服务 47 条单测通过，重建重启后严格冒烟第 15 步通过。

- [x] **E2E 冒烟去 SKIP 化（2026-12-09）**：`e2e-smoke.ps1` 支持自动注册/登录 `e2e_smoke`、自动解析/创建地址、按券门槛选商品、券复用、购物车清理，并新增 `-Strict`（SKIP 即失败）。严格模式 16 步全部 PASS，覆盖交易闭环与 STRIPE 真实拉单对账。

- [x] **`init-dm8-sql.sh` 的 `&orderNo` 与 BOM 问题（2026-12-09）**：`run_sql_file` 现在先检测并剥离 UTF-8 BOM，再在脚本首行写入 `SET DEFINE OFF`，避免 `disql` 把 JSON 中的 `&orderNo=` 当作替换变量等待输入。验证：`bash -n` 通过；在容器内用带 BOM + `&orderNo` 的冒烟 SQL 执行，返回字面值、退出码 0，且对象落在 `MALL_IT`，未触碰 SYSDBA 业务表。

- [x] **DM8 数据库集成测试骨架（2026-12-09）**：父 POM 新增 `db-it` profile（Failsafe，默认 `mvn test` 不执行），新增 `Dm8ItSupport` 与 `ProductStockMapperIT` 4 条用例（预占可用转锁定、库存不足不扣减、事务回滚、`biz_no` 唯一键），并新增 `backend/scripts/init-it-db.ps1` 初始化独立 `MALL_IT` schema。验证：`mvn verify -Pdb-it -pl mall-product-service -am` 4/4 通过；默认 `mvn test -pl mall-product-service -am` 26 条通过且不含 IT。运行需 `MALL_IT_DB_URL/USER/PASSWORD` 环境变量；Failsafe 需显式 `<classesDirectory>` 规避 Spring Boot fat jar 遮蔽主类。

- [x] **`mvn clean` 被运行中 JAR 锁定（2026-12-09）**：IDEA 执行 `clean` 时 `mall-user-service-*.jar` 被服务进程占用而失败。已新增 `backend/scripts/start-services.ps1` / `stop-services.ps1`（UTF-8 BOM，仅匹配 `backend/mall-*/target` 的 `java -jar`），按“停服务 → clean → package（JDK21）→ 启动”完成恢复，10 个服务健康检查全部 UP。后续 clean 前先执行停止脚本，或改用 `spring-boot:run`/不带 clean 的 `package`。

- [x] **Nacos 二次语义核对（2026-12-07）**：11/11 配置仍与仓库备份一致且仅 public 命名空间。语义比对发现 product `stock.import.storage` 在 Nacos 为 `minio`，而本地默认与运行参数均为 `local` 且 MinIO 不可达；已统一为 `${STOCK_IMPORT_STORAGE:local}` 并回读确认，消除重启丢失 CLI 覆盖后库存导入失败的隐患。`order.saga.recovery-*` 为无代码引用的无效残留，保留不动。

- [x] **退款 Webhook 签名回调链路端到端验证（2026-12-07）**：基础设施恢复后，以临时本地测试密钥构造 Stripe `Stripe-Signature`（HMAC-SHA256 + 时间戳）经网关 `POST /api/stripe-pay/refund/webhook`：合法签名 `200 {"received":true}`，篡改签名 `400`。链路证据：payment 日志写入 Outbox（state=SUCCESS）→ `t_local_message` `REFUND_CHANNEL_NOTIFIED` 变 `SENT` → `payment.refund.notified.refund.queue` 消费 → `t_consumer_dedupe` 记录 `STRIPE:evt_sigtest_20261207_001` → `t_refund_info` 与 `t_refund_order` 均推进到 `SUCCESS`（`refund_id=re_sigtest_001`、`success_time` 落库）。验证后已删除测试退款单/Outbox/去重记录，并将 `t_payment_channel.stripe_webhook_secret` 还原为 NULL、重载支付配置缓存；未改业务代码。

- [x] **Nacos 全量 11 份配置复核（2026-12-07）**：public 命名空间 10 个服务 YAML 与 `SEATA_GROUP/seataServer.properties` 均与仓库清单一一对应。修复 gateway 旧 `/api/wx-pay/refunds/**` 通配路由及缺失的下游超时，并修正备份中过旧的监控暴露项；已发布、回读并单独重启 gateway。最终 11/11 配置一致，gateway health/metrics/prometheus 均为 200，公开路由冒烟通过；其余服务与 Seata 配置无漂移。

- [x] **Nacos order/user/cart/product/bill/两个 BFF 配置对齐（2026-12-07）**：七份实际值已逐份与仓库备份比对、发布并回读一致；修复 order 旧 `relay-enabled=false` 与缺失的 `relay-biz-types`，补回 DM8 `socketTimeout=60000` 等漂移项，并移除两个 BFF 的旧持久层/Redis/MQ 覆盖。七进程随后已完成重启，均重新加载 Nacos 且健康检查为 UP；订单 Seata TM/RM 注册成功，网关现行公开接口冒烟通过。`mvn -B -ntp test` 全量通过。

- [x] **Nacos gateway/payment/refund 配置对齐（2026-12-07）**：gateway 补齐 coupons/seckill/Webhook 路由；payment/refund 修正旧架构错误值（`relay-enabled` 由 false 改 true，补 `topology-enabled` 与 `relay-biz-types`），三者（Nacos/本地 application.yml/仓库备份）一致。消除了重启后加载旧值导致 Outbox 中继失效的隐患。

- [x] **领券/秒杀接口 404 与缺表（2026-12-07）**：旧库补建 `t_coupon_template`/`t_user_coupon`/`t_seckill_activity`/`t_seckill_order` 并补种券模板 `WELCOME10`/`FLASH85`；Nacos `mall-gateway.yaml` 补齐 coupons/seckill（用户+管理端）与 stripe/paypal/yungouos Webhook 路由并发布，仓库备份已对齐。e2e 第 8 步领券 PASS，`/api/seckill/activities` code=0。

- [x] **旧库结构与 `schema.sql` 漂移（已修部分）**：补建 `t_sales_daily_stat`/`t_product_sales_daily_stat`，`t_order_info` 补 `user_coupon_id`/`discount_amount`；修复 `SalesDailyStatMapper.xml` 误用 `i.total_amount`（应为 `i.original_total_amount`）。其余表未逐张比对，再遇“无效的列名”按同法补齐。

- [x] **AGENTS.md bill-service `@EnableScheduling` 表述统一**：主类不开启；T+1 自动对账 `DailyAutoReconcileScheduler` 仅在 `mall.reconcile.auto-pull.enabled=true` 时由该类自身条件开启（默认关闭），同步修正 §1 项目基线与 §6 两处表述。

- [x] **OPTIMIZE 第 1/4/8/10 项缺口落地（2026-12-05）**：秒杀 Redis Lua 预扣 + MQ 异步建单（含结果轮询与开关回退）、`t_bill_record` 增加 `currency`/`exchange_rate`、优惠券新增 `CATEGORY` 范围（含结算侧品类数据链路）、`e2e-smoke.ps1` 扩展交易闭环。`mvn clean test` 全绿，`user-ui` 逻辑测试与构建通过。
- [x] **规格目录统一**：plan/spec/tasks/review 已分别归入 `spec/superpowers/{plan,spec,tasks,review}/<feature>/`；含 `.trae/documents` 下 7 个特性与 3 份根级计划；旧 `specs/`、`.trae/specs/`、`.trae/documents/` 已清理，文档内相对链接已修正。
- [x] Stripe 钱包渠道（Google Pay / Apple Pay）账单取数错误：walletType 原取自 `payment_method_options.card.wallet`（请求选项），已改为 `payment_method_details.card.wallet.type`；退款补 `expand[]=payment_intent`。
- [x] 退款 Webhook 收口后 refund-service 的微信 SDK 依赖已移除（`wechatpay-apache-httpclient`）。

## 已知约定（避免踩坑）

- mvn 默认走 JDK 8，所有 Maven 命令需显式 `JAVA_HOME=D:\develop\java\jdk21.0.11_10`。
- PowerShell 5 不支持 `&&`/`||`，用 `;`；`-Dtest=A,B` 需加引号。
- 网关退款回调与退款申请共享 `/api/wx-pay/refunds` 前缀，路由必须精确到 `/notify` 单段与 `*/*` 两段，不可整体移动。
