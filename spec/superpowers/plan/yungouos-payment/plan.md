# YunGouOS 聚合支付接入与旧支付渠道废弃实施计划（PLAN）

> **状态**：实施计划（Plan），待评审确认后进入开发。  
> **配套规格**：[spec.md](../../spec/yungouos-payment/spec.md)（协议契约、数据字典、状态流转、安全校验与验收用例）。  
> **约束基线**：[AGENTS.md](../../../../AGENTS.md)、[README.md 第 15 章](../../../../README.md#15-代码导览)。

---

## 1. 背景与目标

### 1.1 现状痛点

当前支付服务（`mall-payment-service`）直连两套官方渠道：

1. **微信直连（`WXPAY` V3 / `WXPAY_V2`）**：依赖商户 API 证书、私钥、APIv3 密钥及自动拉取平台证书（`ScheduledUpdateCertificatesVerifier`），对个人/测试开发者而言商户证书过期、续期与企业资质门槛高，且当前测试商户证书已过期导致 `/v3/certificates` 返回 `401 商户证书已过期`、响应验签失败。
2. **支付宝直连（`ALIPAY`）**：需要维护应用私钥与支付宝公钥，且仅提供 PC 电脑网站表单跳转（`alipay.trade.page.pay`），在手机端 H5（`user-ui` 最大 480px 画布）体验不统一。

### 1.2 演进目标

在**严格遵守 [AGENTS.md](../../../../AGENTS.md) 全部支付/退款/并发/DDD 不变量**的前提下：

1. **新增 YunGouOS 支付渠道**：接入 YunGouOS 开放平台（`https://api.yungouos.com`），支持：
   - **YunGouOS 微信扫码支付（`YUNGOUOS_WXPAY`）**：Native 扫码支付、异步回调验签、主动查单、关单、退款、退款状态查询。
   - **YunGouOS 支付宝支付（`YUNGOUOS_ALIPAY`）**：Native 扫码支付、异步回调验签、主动查单、关单、退款、退款状态查询。
2. **废弃原有直连微信与支付宝渠道（不移除代码）**：
   - 原有 `WXPAY`、`WXPAY_V2`、`ALIPAY` 全部代码（Controller、Service、Gateway、SDK 依赖、单元测试）**原地保留，不做物理删除**。
   - 通过代码 `@Deprecated` 注解 + 数据库 `deprecated` 标记 + 默认 `DISABLED` 状态，将其从**新下单与收银台可选列表**中下线。
   - **历史订单全兼容**：存量已创建的 `WXPAY` / `ALIPAY` 订单仍可正常查单、关单、退款与账账核对，不产生断链或历史数据悬空。
3. **复用现有支付成交与风控主干**：
   - 完整复用 `t_payment_order`（1:N 支付尝试）、`t_payment_deal`（`order_no`/`payment_no` 双唯一成交事实）、Redisson 分布式锁 + Fence 围栏令牌、Outbox 事件（`PAYMENT_SUCCEEDED` / `DUPLICATE_PAYMENT_DETECTED` / `PAYMENT_LATE_ARRIVED`）与退款防超退体系。

### 1.3 非目标（一期不做）

- 不移除任何原有 `WxPay*`、`WxPayV2*`、`AliPay*` 源码、Mapper、网关路由或 Maven 依赖。
- 一期不接入 YunGouOS 分账、花呗分期、刷脸支付、微信 JSAPI 公众号授权登录（聚焦 Native 扫码支付闭环，后续可扩展）。
- 一期不改造 `mall-bill-service` 微信官方 XLSX 账单核对逻辑（保留对历史微信账单的兼容；YunGouOS 账单对账作为二期演进）。

---

## 2. 核心架构决策与方案比选

### 2.1 渠道拆分模型：`YUNGOUOS_WXPAY` + `YUNGOUOS_ALIPAY` vs 单一 `YUNGOUOS`

| 维度 | 方案 A（推荐）：拆分为 `YUNGOUOS_WXPAY` 与 `YUNGOUOS_ALIPAY` | 方案 B：单一 `YUNGOUOS` 渠道 |
|---|---|---|
| 商户凭据隔离 | YunGouOS 平台微信商户号与支付宝商户号各自独立（独立 `mch_id` 与签名 `key`），拆分为两条 `t_payment_channel` 记录天然隔离、零字段冲突 | 单条记录需塞入两套 `mch_id`/`key`，配置与密钥掩码逻辑复杂 |
| 用户端收银台体验 | 用户直接选择「微信支付」或「支付宝支付」，与现有 `paymentType` + `paymentAppId` 模型完全一致 | 需在收银台增加二级子渠道参数，改动订单表结构 |
| 多渠道支付尝试（1:N） | 同一订单可先用 `YUNGOUOS_WXPAY` 创建尝试，未付时切换 `YUNGOUOS_ALIPAY`，原生复用 `PaymentOrderService` 复用/关旧机制 | 同一渠道内切换底层通道会破坏活跃支付单复用语义 |
| 查单/关单/退款路由 | 直接注册到既有 `ChannelPaymentQueryDispatcher`、`ChannelOrderStatusDispatcher`、`PaymentChannelRefundInternalApiAdapter` | 需要在每个分发器内部再做二级路由 |

**结论**：采用 **方案 A**，新增 `YUNGOUOS_WXPAY` 与 `YUNGOUOS_ALIPAY` 两个渠道编码与 `PayType` 枚举值。

### 2.2 渠道客户端选型：轻量自封装 HTTP 客户端 vs 官方 `yungouos-pay-sdk`

| 维度 | 方案 A（推荐）：基于 JDK 21 `HttpClient` 自封装 `YunGouOsHttpClient` + `YunGouOsSignUtil` | 方案 B：引入 `com.yungouos.pay:yungouos-pay-sdk` |
|---|---|---|
| 依赖洁净度 | **零新增三方传递依赖**；完全原生适配 JDK 21 + Spring Boot 3.5 + Jakarta EE 10 | 携带较旧版 Hutool / Fastjson / `javax.servlet` 传递依赖，易与 Boot 3.5 冲突 |
| 可测性与可观测性 | 可注入自定义 `domain`（默认 `https://api.yungouos.com`）与 Mock 客户端，易于编写纯单测并统一接入超时与日志脱敏 | 静态方法 `WxPay.nativePay(...)` 硬编码 URL 与全局 HTTP 客户端，极难单测与治理超时 |
| 协议复杂度 | YunGouOS 全系列接口均为标准表单 POST/GET + ASCII 排序 MD5 签名，协议简洁清晰，自封装代码量可控（< 300 行） | SDK 封装收益有限 |
| 符合 `AGENTS.md` 约束 | 独立 HTTP 客户端，不走 Feign，严格符合规则 | 符合规则 |

**结论**：采用 **方案 A**，在 `mall-payment-service` 的 `infrastructure.gateway` 下实现独立的 `YunGouOsHttpClient` 与 `YunGouOsSignUtil`。

### 2.3 旧渠道废弃方式：标记废弃（不删代码）

| 维度 | 方案 A（推荐）：`t_payment_channel` 新增 `deprecated CHAR(1) DEFAULT '0'` + 代码 `@Deprecated` | 方案 B：仅靠 `channel_status = 'DISABLED'` |
|---|---|---|
| 语义区分度 | 明确区分「临时维护禁用（`DISABLED` + `deprecated=0`）」与「永久废弃（`DISABLED` + `deprecated=1`）」 | 管理员容易误点「启用」把已废弃渠道重新开启 |
| 历史订单兼容 | 废弃渠道禁止新建订单与发起新支付单，但历史订单的查单、关单、退款继续走原代码 | 无法区分历史兼容与禁用拦截 |
| 前端呈现 | 管理端展示「已废弃」灰色标签并禁止重新启用（或二次强提醒）；用户端自动过滤不可选 | 前端无法提示渠道已废弃 |

**结论**：采用 **方案 A**。`t_payment_channel` 新增 `deprecated CHAR(1) DEFAULT '0' NOT NULL`；初始化脚本中将 `WXPAY`、`ALIPAY` 设为 `channel_status = 'DISABLED'`、`deprecated = '1'`，并新增 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY` 渠道与默认支付应用。

### 2.4 外部订单号映射（`out_trade_no`）

- YunGouOS 下单时 `out_trade_no` 传入平台 **`PaymentOrder.paymentNo`**（而非 `orderNo`），原因：
  1. 本系统允许单个订单存在 `1:N` 笔支付尝试（`t_payment_order`），传 `paymentNo` 天然避免同一订单跨渠道/重试下单时发生外部商户单号冲突；
  2. `paymentNo` 格式如 `PMO20261201...`（24 位），完全满足 YunGouOS `out_trade_no` 长度要求；
  3. 回调与查单时通过 `outTradeNo`（即 `paymentNo`）直接精准定位唯一的 `PaymentOrder` 及其所属渠道凭据（`mchId`、`key`），再通过 `PaymentSuccessService` 推进唯一成交事实 `t_payment_deal(order_no, payment_no)`。

---

## 3. 系统架构与影响面

```mermaid
flowchart TB
    subgraph UI["前端工程"]
        UUI["user-ui :3000<br/>收银台仅展示未废弃的启用渠道<br/>YunGouOS 微信/支付宝统一扫码弹窗"]
        AUI["admin-ui :3002<br/>支付渠道配置支持 YunGouOS mchId/key<br/>旧 WXPAY/ALIPAY 标记「已废弃」"]
    end

    subgraph GW["mall-gateway :8080"]
        R1["/api/yungouos-pay/refund/notify → mall-refund-service"]
        R2["/api/yungouos-pay/** → mall-payment-service"]
        R3["/api/checkout/** → mall-order-service"]
    end

    subgraph ORDER["mall-order-service :8085"]
        CC["CheckoutController<br/>新增 /orders/{orderNo}/yungouos-pay<br/>旧 /wxpay /alipay 标注 @Deprecated"]
        CTX["CheckoutTxService<br/>校验渠道未废弃且已启用"]
    end

    subgraph PAY["mall-payment-service :8086"]
        YGC["YunGouOsPayController<br/>支付回调 / 主动查单 / 关单"]
        YGS["YunGouOsPayServiceImpl<br/>下单 / 回调处理 / 查单 / 关单 / 退款"]
        YGH["YunGouOsHttpClient + YunGouOsSignUtil<br/>表单请求 + MD5 签名/验签"]
        DISP["ChannelPaymentQueryDispatcher<br/>ChannelOrderStatusDispatcher<br/>PaymentChannelRefundInternalApiAdapter"]
        LEG["[Deprecated 保留] WxPay* / WxPayV2* / AliPay*<br/>仅服务存量历史订单查单/关单/退款"]
        PSS["PaymentSuccessService<br/>t_payment_deal 双唯一 + Outbox 事件"]
    end

    subgraph REFUND["mall-refund-service :8087"]
        RF["RefundController / RefundServiceImpl<br/>新增 YunGouOS 退款回调入口<br/>通过 PaymentChannelRefundApi 发起/同步退款"]
    end

    UUI --> GW
    AUI --> GW
    R3 --> CC --> CTX
    CC -.->|"Feign PaymentCheckoutApi"| YGS
    R2 --> YGC --> YGS --> YGH
    YGS --> PSS
    DISP --> YGS
    DISP -.->|"历史订单兼容"| LEG
    R1 --> RF -.->|"Feign PaymentChannelRefundApi"| DISP
```

### 受影响模块清单

| 模块 | 改动性质 | 核心变更点 |
|---|---|---|
| `backend/env/sql/dm8/schema.sql` | 表结构 & 种子数据 | `t_payment_channel` 新增 `deprecated`、`yungouos_mch_id`、`yungouos_key` 列；旧 `WXPAY`/`ALIPAY` 标记废弃；预置 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY` 渠道与应用 |
| `mall-common` | 鉴权白名单 | `AuthInterceptor.isPublic` 显式放行 YunGouOS 支付/退款异步回调路径 |
| `mall-api-payment` | 公共契约 | `PayType` 新增 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY`；`PaymentConfigGateway` 新增常量；`PaymentCheckoutApi` 新增 YunGouOS 统一下单方法；新增 `YunGouOsPayVO`；`PaymentChannel` / `PaymentAppConfig` 扩展字段 |
| `mall-payment-service` | 核心实现 | 新增 YunGouOS 领域端口、应用服务、HTTP 客户端、MD5 签名工具、回调 Controller；接入三个分发器；`PaymentChannelServiceImpl` 支持 `yungouosKey` 掩码与废弃校验；旧微信/支付宝类加 `@Deprecated` |
| `mall-order-service` | 下单与收银台 | `CheckoutTxService` 支持新渠道映射并拦截废弃渠道下单；`CheckoutController` 新增 `/api/checkout/orders/{orderNo}/yungouos-pay`；旧 `/wxpay`、`/alipay` 标注 `@Deprecated` |
| `mall-refund-service` | 退款回调 | 新增 YunGouOS 退款异步通知入口（委托 `PaymentChannelRefundApi` 验签并推进退款状态） |
| `mall-gateway` & `backend/nacos/config/mall-gateway.yaml` | 路由配置 | `/api/yungouos-pay/refund/notify` 路由至 `mall-refund-service`；`/api/yungouos-pay/**` 路由至 `mall-payment-service` |
| `user-ui` | 用户收银台 | 过滤已废弃渠道；下单与待支付订单支持 YunGouOS 微信/支付宝扫码支付弹窗与状态轮询 |
| `admin-ui` | 支付配置台 | `PaymentConfig.jsx` 支持配置 YunGouOS `mch_id`、`key`、`domain`、`notifyUrl`；旧渠道展示「已废弃」标签与只读提示 |
| `README.md` | 文档同步 | 同步第 2、10、15 章支付渠道说明、新路由、配置项、测试基线与存量库迁移 DDL |

---

## 4. 分阶段实施计划（Milestones）

### Phase 1：数据库 Schema、公共契约与鉴权白名单
1. 修改 `backend/env/sql/dm8/schema.sql`（同步提供存量库无损 `ALTER TABLE` 迁移语句）：
   - `t_payment_channel` 新增 `deprecated`、`yungouos_mch_id`、`yungouos_key`；
   - 更新种子数据：旧 `WXPAY`/`ALIPAY` 设 `channel_status='DISABLED', deprecated='1'`；新增 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY` 渠道及默认 `t_payment_app`。
2. 更新 `mall-api-payment`：
   - `PayType` 扩展 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY`（保留原 `WXPAY`、`ALIPAY` 并标注 `@Deprecated`）；
   - `PaymentConfigGateway` 新增 `CHANNEL_YUNGOUOS_WXPAY`、`CHANNEL_YUNGOUOS_ALIPAY`；
   - `PaymentCheckoutApi` 新增 `YunGouOsPayVO createYunGouOsNative(String orderNo, String channelCode)`；
   - 扩展 `PaymentChannel`、`PaymentAppConfig` 模型字段。
3. 更新 `mall-common` 的 `AuthInterceptor` 白名单与 `AuthInterceptorTest`。

### Phase 2：YunGouOS 基础设施与支付核心能力（`mall-payment-service`）
1. 实现 `YunGouOsSignUtil`（ASCII 升序 MD5 签名、常量时间验签）与 `YunGouOsAmountUtil`（`BigDecimal` 分↔元精确转换）。
2. 实现 `YunGouOsHttpClient`（基于 JDK 21 `HttpClient`，支持连接/读取超时、表单编码、JSON 响应解析、脱敏日志）。
3. 实现 `YunGouOsPayServiceImpl`：
   - Native 扫码下单（微信/支付宝）；
   - 异步支付回调处理（验签 → 商户号与金额校验 → `PaymentSuccessService` 成交推进 → 返回 `"SUCCESS"`）；
   - 主动查单与状态同步（实现 `ChannelPaymentQueryHandler`）；
   - 超时查单/关单（接入 `ChannelOrderStatusDispatcher`）；
   - 渠道退款、退款查单、退款回调验签（接入 `PaymentChannelRefundInternalApiAdapter`）。
4. 新增 `YunGouOsPayController`（`/api/yungouos-pay/**`）并扩展 `PaymentInternalController` 内部端点。
5. 更新 `PaymentChannelServiceImpl`、`PaymentChannelMapper`、`PaymentConfigLoader`：支持 `yungouosKey` 读写掩码（`******`）与 `deprecated` 字段持久化。
6. 为旧 `WxPayController`、`WxPayV2Controller`、`AliPayController`、`WxPayOrderService`、`WxPayRefundService`、`AliPayServiceImpl` 标注 `@Deprecated(forRemoval = false)`。

### Phase 3：订单、退款与网关集成
1. `mall-order-service`：
   - `CheckoutTxService` 支持 `YUNGOUOS_WXPAY`、`YUNGOUOS_ALIPAY` 映射，拒绝向 `deprecated = true` 或 `DISABLED` 渠道新建订单；
   - `CheckoutController` 新增 `POST /api/checkout/orders/{orderNo}/yungouos-pay`；
   - `PaymentCheckoutRemoteAdapter` 与 `PaymentInternalFeignClient` 补齐对应远程调用。
2. `mall-refund-service`：
   - 新增 `POST /api/yungouos-pay/refund/notify` 回调入口，委托 `PaymentChannelRefundApi` 解析验签后幂等推进退款状态。
3. `mall-gateway`（本地 `application.yml` 与 `backend/nacos/config/mall-gateway.yaml`）补齐 `/api/yungouos-pay/refund/notify` 与 `/api/yungouos-pay/**` 路由。

### Phase 4：前端改造（`user-ui` & `admin-ui`）
1. `user-ui`：
   - 结算与支付方式选择器只展示启用且未废弃的渠道；
   - 新增 `checkoutApi.yungouosPay(orderNo)`，复用二维码支付弹窗 + 轮询 `pay-query` 跳转支付成功页；
   - 历史旧渠道待支付订单兼容展示提示。
2. `admin-ui`：
   - `PaymentConfig.jsx` 渠道表单支持 `YUNGOUOS_WXPAY` / `YUNGOUOS_ALIPAY` 的商户号、签名密钥（掩码回填）、网关域名与回调地址配置；
   - 废弃渠道展示「已废弃」Tag 与提示文案，保留只读查看以便运维核对历史订单凭据。

### Phase 5：测试、回归与文档同步
1. 补齐后端单元测试（不启 Spring 上下文、不依赖 DM8）：
   - `YunGouOsSignUtilTest`（签名、验签、空值过滤、篡改拒绝）；
   - `YunGouOsAmountUtilTest`（分/元边界换算、非法格式拒绝）；
   - `YunGouOsPayServiceImplTest`（下单、回调金额不匹配拒绝、重复回调幂等、关单前已支付防误关、退款与同步）；
   - 更新 `PaymentChannelServiceImplTest`（`yungouosKey` 掩码、废弃标记）、`AuthInterceptorTest`（新回调白名单）；
   - 确认 7 个领域 `*DomainArchitectureTest` 全部通过。
2. 补齐前端逻辑测试并构建验证：
   - `backend`: `mvn clean test`
   - `user-ui`: `npm run test:logic && npm run build`
   - `admin-ui`: `npm run test:logic && npm run build`
3. 同步更新 `README.md`（含第 15 章架构导览、配置项、路由表、测试基线与存量库迁移 SQL）。

---

## 5. 风险与回滚方案

| 风险项 | 缓解措施 |
|---|---|
| 金额分/元换算精度丢失 | 强制 `BigDecimal` 精确转换，回调金额必须与 `PaymentOrder.amount` 分级完全相等才入账 |
| 异步回调被伪造或重放 | 强制 MD5 验签 + 商户号比对 + `PaymentSuccessService` 分布式锁与 `t_payment_deal` 双唯一兜底 |
| 存量 `WXPAY` / `ALIPAY` 历史订单无法查单或退款 | 保留全部旧渠道代码与分发器路由，仅拦截“新下单”与“新支付尝试” |
| 网关路由顺序错误导致退款回调落入支付服务 | `/api/yungouos-pay/refund/notify` 放入 `mall-refund-service` 路由（排在 `mall-payment-service` 之前） |
| **回滚方案** | 本次不删除任何旧渠道代码。若需回滚：在管理后台或数据库将 `YUNGOUOS_*` 渠道置为 `DISABLED`，将 `WXPAY`/`ALIPAY` 恢复为 `ENABLED` & `deprecated='0'` 并刷新支付配置缓存即可即时切回，无需代码回退。 |
