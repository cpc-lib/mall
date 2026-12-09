# HANDOFF

> 交接说明。开工前请先读本文件、`OPTIMIZE.md`、`ISSUE.md`。

## 最近一次交接：领券/秒杀链路、网关路由与 Nacos 配置核对修复（2026-12-07）

- 根因 A（DB 缺表）：旧库缺 `t_coupon_template`/`t_user_coupon`/`t_seckill_activity`/`t_seckill_order`，已按 `schema.sql` 建表 + 索引，并补种演示券模板 `WELCOME10`(id=1)、`FLASH85`(id=2)。
- 根因 B（网关路由）：Nacos `mall-gateway.yaml` 为旧版，缺 `/api/coupons/**`、`/api/seckill/**`、`/api/admin/coupons/**`、`/api/admin/seckill/**` 及 stripe/paypal/yungouos Webhook 路由，覆盖本地新配置，导致券/秒杀接口被错路由到 user-bff（`NoResourceFoundException`，冒烟第 2 步曾为假阳性 PASS）。已通过 Nacos Open API 补齐并发布，网关自动刷新生效；仓库备份 `backend/nacos/config/mall-gateway.yaml` 已同步对齐。
- 验证：`e2e-smoke.ps1 -AdminPassword 'Admin@123456' -UserToken <token> -ProductId 16 -CouponTemplateId 2` 第 1–14、16 步全部 PASS；`/api/coupons/templates`、`/api/seckill/activities` 均 code=0。
- 第 15 步（多渠道拉单对账）：保持 SKIP。`/api/reconciliation/bill/pull` 需真实访问 Stripe/PayPal/支付宝/微信渠道 API，要求真实渠道凭据（如 `t_payment_channel.stripe_secret_key` 填 sk_test 密钥）与外网；当前库中凭据为空，用户确认暂不配置。
- 运维要点：Nacos 配置中心的 `mall-gateway.yaml`、本地 `mall-gateway/src/main/resources/application.yml`、仓库备份三者路由须一致；后续新增路由请三处同步。
- payment/refund Nacos 配置核对（2026-12-07）：发现 Nacos 中两者均为旧架构错误值（`local-message.relay-enabled: false`、缺 `payment.event.topology-enabled` 与 `relay-biz-types`，refund 注释还写"由 user-bff 统一中继"）。已将仓库备份 `mall-payment-service.yaml`/`mall-refund-service.yaml` 原样发布到 Nacos，现三者一致：payment `relay-enabled=true` + `relay-biz-types=PAYMENT_SUCCEEDED,DUPLICATE_PAYMENT_DETECTED,REFUND_CHANNEL_NOTIFIED`；refund `relay-enabled=true` + `relay-biz-types=REFUND_SYNC`，两者 `topology-enabled=true`。当前运行态中继正常，未重启；修正消除了"重启后加载旧值导致中继失效"的隐患。其余服务（order/user/cart/product/bill/BFF）Nacos 配置未逐一核对。
- order/user/cart/product/bill 及两个 BFF Nacos 配置核对（2026-12-07）：七份实际值均与仓库备份存在漂移，已逐份发布并回读确认一致。关键修复为 order `local-message.relay-enabled=false → true`，补回 `relay-biz-types=ORDER_CLOSE,PAYMENT_LATE_ARRIVED`；order/user/cart/product/bill 的 DM8 URL 补回 `socketTimeout=60000`，cart 补回 `mapper-locations`；两个 BFF 移除 Nacos 中旧有 datasource/Redis/RabbitMQ/MyBatis 与支付配置覆盖，恢复无状态进程配置。七个进程均收到 Nacos 刷新事件且 `/actuator/health=UP`，未重启；`@ConditionalOnProperty` 的 Bean 装配仍以重启后生效为准，本次消除了后续重启加载旧值的隐患。验证：`mvn -B -ntp test` 21 个模块 BUILD SUCCESS；`clean test` 因运行中的 `mall-user-service` JAR 文件锁无法清理而停止，未为构建中断服务。回滚可通过 Nacos 历史版本恢复本次七份配置。
- 七进程重启应用新配置（2026-12-07）：已重启 order/user/cart/product/bill/user-bff/admin-bff，保留 user/cart `--local-message.relay-enabled=false`、product `--stock.import.storage=local` 与 order `--seata.registry.type=file --seata.service.grouplist.default=127.0.0.1:8091` 参数。七个进程启动时均成功加载各自 Nacos 配置，健康检查全部 UP；order Seata TM/RM 均成功注册到 `127.0.0.1:8091`。gateway/payment/refund 未重启且保持健康。网关现行公开接口 `/api/product/page`、`/api/product/spu/page`、`/api/coupons/templates`、`/api/seckill/activities` 均 HTTP 200 且 code=0。
- Stripe 沙箱配置（2026-12-09）：确认 `t_payment_channel[STRIPE]` 已配置 `sk_test`/`pk_test`（`ENC:v1` 加密落库，长度 107），Stripe API `/v1/account` 返回 200，并成功创建 `cs_test_...` Checkout Session（`livemode=false`）；`currency=cny`，success/cancel 指向 `localhost:3000`。原 `stripe_webhook_secret` 仅为 6 位无效值，已下载 Stripe CLI 1.56.1 到 `%LOCALAPPDATA%\stripe-cli`，用 CLI 生成的 70 位 `whsec_` 更新渠道（`PUT /api/payment-channel/5`，自动重载缓存）。用官方 `stripe trigger checkout.session.completed` 验证 Stripe → CLI → gateway → payment 验签链路返回 `[200]`，篡改签名返回 400。CLI 以 WMI 方式脱离会话常驻（PID 32708），日志 `backend/logs/stripe-listen.out.log`；该进程停止后本地 Webhook 转发即失效。

- Nacos 二次语义核对（2026-12-07）：全量清单仍为 public 命名空间 10 个服务 YAML + `SEATA_GROUP/seataServer.properties`，11/11 与仓库备份逐字节一致；另以脚本将 Nacos 覆盖值与各服务本地 `application.yml` 做语义比对，发现 product `stock.import.storage` 在 Nacos 为 `minio`、本地默认与运行参数均为 `local`，且 MinIO 不可达（重启若丢失 CLI 覆盖会走 MinIO 导致库存 Excel 导入失败）。已将 Nacos 与仓库备份统一改为 `${STOCK_IMPORT_STORAGE:local}` 并回读确认；product 已收到刷新（`Refresh keys changed: []`，运行态仍为 `local`），无需重启。`order.saga.recovery-delay-ms/recovery-scan-ms` 仅存在于 Nacos 且无任何代码引用，属无效残留配置，未改动。user-service 的 Feign 超时、两个 BFF 的 `*.service.base-url`/jackson 覆盖为有意配置。
- 后端启停脚本与 `mvn clean` 文件锁处理（2026-12-09）：新增 `backend/scripts/start-services.ps1`（`java -jar` 启动 10 个进程，保留 user/cart `relay-enabled=false`、product `storage=local`、order Seata file 参数；已在运行则 SKIP）与 `stop-services.ps1`（只匹配 `backend/mall-*/target` 下的 `java -jar`，不误杀 IDE/Maven）。事件起因是 IDEA `mvn clean` 因运行中的 `mall-user-service-*.jar` 被锁定而失败；已按“停服务 → clean（成功）→ package（需 JDK21，命令行 Maven 默认 JDK8 会报 class 61/52）→ 启动”恢复，10 个服务健康检查全部 UP。脚本含中文，已统一写为 UTF-8 BOM 以兼容 PowerShell 5；README 10.3 已补充用法。验证：脚本先对运行中服务全部 SKIP，再停止 10 个、启动 10 个均成功。
- DM8 数据库集成测试骨架（2026-12-09）：父 POM 新增 `db-it` profile（Failsafe，默认 `mvn test` 不执行）；新增 `Dm8ItSupport`（独立 schema、Hikari、MyBatis-Plus `SqlSessionFactory`、事务模板）与 `ProductStockMapperIT` 4 条用例：预占可用转锁定、库存不足不扣减、事务回滚、`t_inventory_transaction.biz_no` 唯一键。新增 `backend/scripts/init-it-db.ps1` 初始化独立 schema（默认 `MALL_IT`，拒绝 SYSDBA）。`verify -Pdb-it` 结果 4/4 通过；默认 `mvn test -pl mall-product-service -am` 26 条通过且 surefire 报告不含 `*IT`。Failsafe 需显式 `<classesDirectory>`，否则 Spring Boot fat jar 会遮蔽主类。初始化中的两个坑：`disql` 会把 JSON 里的 `&orderNo` 当替换变量等待输入，需 `SET DEFINE OFF`；`schema.sql` 的 UTF-8 BOM 拼到非首行会被当成语句内容，需先去掉 3 字节。服务已按脚本恢复，10 个进程健康检查全部 UP。共享 `backend/env/scripts/dm8/init-dm8-sql.sh` 的同类问题也已修复：`run_sql_file` 先检测并剥离 UTF-8 BOM，再在脚本首行写入 `SET DEFINE OFF`；`bash -n` 与容器内带 BOM + `&orderNo` 的冒烟均通过，冒烟对象落在 `MALL_IT`，未触碰 SYSDBA 业务表。
- E2E 冒烟去 SKIP 化（2026-12-09）：`e2e-smoke.ps1` 未提供 `-UserToken` 时自动注册/登录 `e2e_smoke`，自动解析/创建收货地址、按券门槛选择最便宜可售商品、领券失败时复用已有未使用券、下单前清空购物车；新增 `-Strict`，任何 `[SKIP]` 转为失败。严格模式 16 步全部 `PASS`（exit 0），覆盖下单、mark-paid、发货、退款申请/受理、STRIPE 拉单对账、统计刷新。过程中发现并修复真实缺陷：`/v1/refunds` 列表展开应为 `expand[]=data.payment_intent`，原 `expand[]=payment_intent` 被 Stripe 拒绝并导致第 15 步失败；支付服务 47 条单测通过，重建并重启后第 15 步通过。
- E2E 夜间自动化（2026-12-09）：新增 `backend/scripts/e2e-nightly.ps1`（`-Strict` 冒烟、默认对账昨日 STRIPE、结果写 `backend/logs/e2e-nightly-*.log` 并返回退出码）与 `register-nightly-e2e.ps1`（注册每日 02:30 计划任务，需管理员 PowerShell，密码存 HKCU `MALL_ADMIN_PASSWORD`，仅登录态有效）。`e2e-smoke.ps1` 第 15 步新增幂等处理：同渠道同账单日已导入时查询 `/api/reconciliation/imports` 确认批次后按通过，夜间重跑不再失败。验证：非提权注册给出明确权限报错；提权注册 `MallE2E-Nightly` 成功（State=Ready，NextRun 次日 02:30），手动触发一次 `LastTaskResult=0`，日志 16 步全 PASS。未接入 GitHub 托管 CI 的原因：DM8 驱动与 Nacos 达梦 Mapper 插件未纳入仓库，且 10 个 JVM + 中间件超出 7GB runner 内存。
- 重复下单幂等补强（2026-12-09）：新增 `OrderCreatedException`，`CheckoutSagaService` 在 Saga `SU` 后读取订单详情失败时改抛该异常，`OrderIdempotencyService` 据此把记录推进 `SUCCESS`（报文为空），同 key 重试不再重建订单；`markSuccess` 失败重试一次并告警，避免长期停留 `PROCESSING`。前端新增 `user-ui/src/utils/checkoutIdempotency.js`，按“支付方式/地址/券/已选商品数量”指纹在 `sessionStorage` 复用幂等键、成功后清理，覆盖响应丢失后重复点击。测试：`OrderIdempotencyServiceTest` 12 条、`checkout-idempotency.test.mjs` 7 条；全量 `mvn -B -ntp test` 195 条通过（order-service 50 条），`user-ui` 逻辑测试 20 条与 `npm run build` 通过。存储兼容：`sessionStorage` 被禁用、读取抛 `SecurityError` 或写入失败时自动降级为页面内存并始终镜像，保证无异常且重试复用同一键。回滚点：上述 4 个后端文件与 2 个前端文件。

- 退款 Webhook 签名回调端到端验证（2026-12-07）：基础设施已恢复（DM8/Redis/RabbitMQ/Nacos 可达），payment/refund/gateway 健康，`payment.refund.notified.refund.queue` 有消费者。因 `t_payment_channel` 各渠道密钥均为空，采用临时本地 Stripe 测试密钥生成合法 `Stripe-Signature`（HMAC-SHA256）直连网关验证：合法签名返回 200，篡改签名返回 400（"Stripe Webhook 验签失败"）。链路完整走通：payment 写 Outbox（`t_local_message` REFUND_CHANNEL_NOTIFIED，状态 SENT）→ refund 消费 → `t_consumer_dedupe` 记录 → `t_refund_info`/`t_refund_order` 均变 SUCCESS。验证后已清理测试退款单、Outbox、去重记录，并把 `stripe_webhook_secret` 还原为 NULL 后调用 `/api/payment-config/reload` 重载缓存。注意：支付配置有内存缓存，直改库后必须调用该接口或重启 payment 服务才生效。PayPal/微信/YunGouOS 仍需真实商户凭据补验。

- Nacos 全量 11 份配置复核（2026-12-07）：Nacos public 命名空间实际为 10 个 mall 服务 YAML + `SEATA_GROUP/seataServer.properties`，与仓库 11 份备份一一对应，无额外 dataId。全文比对发现 gateway 实际值回退为旧配置：`/api/wx-pay/refunds/**` 过宽，会再次把 `/refunds/notify` 错路由到 refund，且缺下游 connect/response timeout；已重新发布仓库路由配置。另发现 gateway 仓库备份的 `management.endpoints.web.exposure.include` 仍为旧值 `health,info`，会覆盖本地 `health,info,metrics,prometheus`，已修正备份并发布，随后单独重启 gateway 使端点注册生效。其余 9 个 mall 服务配置及 Seata 配置均无漂移，Seata 容器与 order 健康。最终 11/11 回读一致；gateway 启动加载 Nacos 成功、health/metrics/prometheus 均 200，商品/领券/秒杀公开路由冒烟均 code=0。真实渠道签名回调仍按 ISSUE 待单独验证。

## 最近一次交接：测试库结构补齐 + 销售统计 SQL 修复（2026-12-05）

- 管理员密码：`t_user.admin` 实为 `Admin@123456`（hash/salt 与 `schema.sql` 种子一致），已按种子值幂等复位，并通过 `POST /api/auth/login` 实测下发 token。
- 旧库补齐：创建 CQRS 宽表 `t_sales_daily_stat`、`t_product_sales_daily_stat`（定义与 `schema.sql` 一致）；`t_order_info` 补 `user_coupon_id`、`discount_amount` 两列。
- 代码缺陷：`SalesDailyStatMapper.xml` 的 `mergeDailyProductSalesStat` 引用了不存在的 `i.total_amount`，改为 `i.original_total_amount`（`schema.sql` 的 `t_order_item` 无 `total_amount` 列）。
- 验证：`mvn -pl mall-order-service -am test` 通过；重跑 `e2e-smoke.ps1 -AdminPassword 'Admin@123456'`，第 1–6 步全部 PASS（8–16 因缺 `-UserToken/-ProductId` SKIP）。
- 回滚：代码侧仅回退 `SalesDailyStatMapper.xml` 一处；建表/补列为本地测试库运维，未改 `schema.sql`。

## 环境状态（2026-12-05 测试）

- Docker Desktop 已启动；compose 项目 `payment-demo-infra` 核心服务运行中：dm8（5236，healthy）、redis（6379）、rabbitmq（5672/15672）、nacos（8848，healthy，控制台 8880）、seata（8091）。观测栈 zipkin/elasticsearch/logstash/kibana 未启动。
- DM8 为旧数据卷，`t_bill_record` 原缺新列，已手工执行 `ALTER TABLE t_bill_record ADD COLUMN currency ... / exchange_rate ...` 同步（`schema.sql` 已含定义，新库初始化自动生效；本次为本地库运维，非增量脚本交付）。
- 测试库现状：`t_order_info` 9 条历史数据，`t_bill_record` 0 条。
- 管理员明文密码已确认：`admin / Admin@123456`，`e2e-smoke.ps1 -AdminPassword 'Admin@123456'` 可执行管理端链路。
- 基础设施连通性已验证：`disql` 可登录 DM8、`redis-cli ping`=PONG、`rabbitmqctl list_queues` 可用、seata 进程存在。
- 全量单测 `mvn clean test`（串行）：BUILD SUCCESS（约 56s）。
- 服务启动：10/10 成功（8080 gateway、8081 user-bff、8082 admin-bff、8083 user、8084 product、8086 payment、8087 refund、8088 bill、8089 cart、8085 order）。order-service 需以 file registry 直连 Seata：`--seata.registry.type=file --seata.service.grouplist.default=127.0.0.1:8091`。原因：通过 Nacos 发现的容器 IP `172.19.0.6:8091` 虽 TCP 可达，但 Seata Netty RM 注册 30s 超时；file registry 走宿主机端口映射可用。`backend/env/docker-compose.yml` 保持原样（`SEATA_IP` 与 entrypoint `-h`/`-Dseata.ip` 尝试均未改变注册 IP，已回退）。
- HTTP 冒烟：`/actuator/health`、`/api/product/list`、`/api/coupons/templates`、`/api/seckill/activities` 均 200；`/api/checkout/orders`、`/api/order-info/**` 未鉴权返回 401（order 路由正常）；`e2e-smoke.ps1` 公开两步 PASS，管理端链路因无管理员明文密码 SKIP。
- 修复回归：`StripeChannelGatewayImpl` 新增包级私有构造器后存在两个构造器，Spring 无法自动选择，启动报 `No default constructor found`；已为 public 构造器加 `@Autowired` 并重新打包，payment-service 正常启动。
- 服务启动脚本：`backend/logs/start-services.ps1`（临时运维脚本，非交付源码）。

## 最近一次交接：OPTIMIZE 缺口落地（2026-12-05）

- 第 1 项秒杀：新增 MQ 异步建单（`seckill.order.exchange` / `seckill.order.create.queue` / failure/parking）、`SeckillOrderCreateConsumer`（requestId 幂等 + Redis 去重）、结果轮询 `GET /api/seckill/order-result/{requestId}`、`user-ui` 轮询；`seckill.async-order.enabled=false` 可回退同步。网关已有 `RateLimitGlobalFilter`（IP+路径限流）。
- 第 4 项：`t_bill_record` 增加 `currency`/`exchange_rate`（schema/PO/Converter/账单解析/Mapper XML + 单测）。
- 第 8 项：优惠券新增 `CATEGORY` 范围；`ProductQueryApi.findCategoryNames` 经 `/internal/product/query/category-names` 打通 product-service，结算按 spuId 批量取品类。
- 第 10 项：`e2e-smoke.ps1` 扩展交易闭环（详见下一条历史交接）。
- 规格：`spec/superpowers/{spec,plan}/seckill-async-order/`。
- 验证：`mvn clean test` BUILD SUCCESS（串行；`-T 1C` 并行 clean 会出现模块类加载竞态，勿用）；`user-ui` `test:logic` 13/13、`build` 通过。
- 回滚：秒杀关开关回退同步；其余各项回退对应文件。
- 另：AGENTS.md §1/§6 已统一 `mall-bill-service` 的 `@EnableScheduling` 表述（主类不开启；`DailyAutoReconcileScheduler` 仅在 `mall.reconcile.auto-pull.enabled=true` 时由该类自身条件开启，默认关闭）。

## 历史交接：端到端冒烟脚本交易闭环（2026-12-05）

- 改了什么：扩展 `backend/scripts/e2e-smoke.ps1`，保留原有 `Step`/PASS/SKIP/FAIL 风格与 1–7 步基础链路，新增可选 8–16 步交易闭环：领券、加购、下单、管理员线下标记支付成功（替代需真实签名的 Stripe/PayPal Webhook）、模拟发货、退款申请、管理员受理退款、可选渠道拉单对账、交易后刷新销售统计。
- 为什么：补齐 `OPTIMIZE.md` 第 10 项“未覆盖下单→支付→退款闭环”的缺口；Webhook 验签无法在无渠道凭据环境自动构造，故用管理员 `mark-paid` 模拟成交。
- 新增参数：`-UserToken`、`-ProductId`、`-Quantity`、`-AddressId`、`-CouponTemplateId`、`-UserCouponId`、`-PaymentType`、`-ReconcileChannel`、`-ReconcileDate`。仓库当前无 SKU 级下单参数，未加 `-SkuId`。
- 关键文件：`backend/scripts/e2e-smoke.ps1`、`README.md`（15.19 测试基线）、`OPTIMIZE.md`、`ISSUE.md`。
- 验证方式：未运行脚本/服务（按要求）；改动为 PowerShell 5 兼容语法，仅需在具备网关与领域服务的环境按 README 命令手工执行。
- 回滚点：回退上述文件即可；`ci.yml` 未改动。

## 历史交接：OPTIMIZE 状态校正（2026-12-05）

- 按代码复核，将 OPTIMIZE.md 第 1（秒杀）、4（多币种）、8（优惠券）、10（冒烟）项由「✅ 已落地」改为「◐ 部分落地」，并逐项补「落地差异」；第 5 项（定时对账）注明默认关闭与条件开启机制。
- 文首增加状态图例（✅/◐/⬜）。
- 实现缺口与待补项见 `ISSUE.md`。

## 历史交接：规格目录统一（含 `.trae/documents` 归档）

- 规格产物已统一到 `spec/superpowers/`，plan/spec/tasks/review 分目录存放：
  - `spec/superpowers/plan/<feature>/plan.md`
  - `spec/superpowers/spec/<feature>/spec.md`
  - `spec/superpowers/tasks/<feature>/tasks.md`
  - `spec/superpowers/review/<feature>/review.md`
- 已归档 `.trae/documents/`：7 个特性目录（p0/p4/p4b/p5/p6/p7/p8）的 spec+tasks，以及 3 份根级计划（`ddd-backend-refactor`、`microservice-split`、`seata-saga-history-cleanup`）。
- 原 `specs/`、`.trae/specs/`、`.trae/documents/` 已清理；文档内相对链接（AGENTS.md / README.md / spec.md / plan.md / backend 源码）已按新层级修正。
- 规则见 `AGENTS.md` §9.1 与 §11。

## 上一轮交接：退款 Webhook 统一收口 + Stripe 钱包账单取数修复

### 改了什么

- 全部渠道支付/退款 Webhook 统一由 `mall-payment-service` 接收验签，解析后写 Outbox 发布 `REFUND_CHANNEL_NOTIFIED`；`mall-refund-service` 由 `RefundChannelNotifiedConsumer` 消费回写 `t_refund_*`。
- 退款渠道回调 URL 不变：`/api/stripe-pay/refund/webhook`、`/api/paypal-pay/refund/webhook`、`/api/yungouos-pay/refund/notify`、`/api/wx-pay/refunds/notify`。
- 删除 refund-service 三个同步 Webhook Controller；`PaymentChannelRefundApi` 仅保留退款发起/查询，移除 4 个 Webhook 验签方法与对应 Feign/`/internal` 端点。
- 修复 Stripe 钱包（APPLE_PAY / GOOGLE_PAY）账单取数：walletType 改取 `payment_method_details.card.wallet.type`，退款 `expand[]=payment_intent` 后取同名路径；`matchesStripeWalletChannel` 严格匹配。

### 关键文件

- 支付侧实现：`backend/mall-payment-service/src/main/java/cc/ivera/payment/application/impl/StripePayServiceImpl.java`、`PayPalPayServiceImpl.java`
- 支付侧入口：`.../interfaces/StripePayController.java`、`PayPalPayController.java`、`WxPayRefundNotifyController.java`、`YunGouOsPayController.java`
- 中继与消费：`.../application/ChannelRefundNotifyRelayService.java`、`backend/mall-refund-service/.../interfaces/mq/RefundChannelNotifiedConsumer.java`
- 账单取数：`.../infrastructure/gateway/StripeChannelGatewayImpl.java`、`.../application/impl/ChannelBillPullServiceImpl.java`
- 路由与配置：`backend/mall-gateway/src/main/resources/application.yml`、`backend/nacos/config/{mall-gateway,mall-payment-service,mall-refund-service}.yaml`
- 规格与审查：`spec/superpowers/{spec,tasks,review}/refund-webhook-centralization/`

### 验证方式

```powershell
# 注意：mvn 默认指向 JDK 8，必须显式指定 JDK 21
$env:JAVA_HOME='D:\develop\java\jdk21.0.11_10'; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"
cd backend; mvn clean test
```

结果：21 个模块 BUILD SUCCESS，168 条测试全绿。

### 回滚点

- 恢复 refund-service 三个 Webhook Controller 与 `PaymentChannelRefundApi` 四个方法前，需先把网关退款回调路径改回 refund-service 路由。
- 网关退款路由精确拆分：refund-service 保留 `/api/wx-pay/refunds`（申请）与 `/api/wx-pay/refunds/*/*`（旧兼容），仅单段 `/notify` 走 payment-service，回滚时勿整体删除前缀。
