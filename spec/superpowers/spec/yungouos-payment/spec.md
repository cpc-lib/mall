# YunGouOS 聚合支付接入与旧渠道废弃实施规格（SPEC）

| 项目 | 内容 |
|---|---|
| 文档状态 | 实施规格（Spec），待评审确认后进入开发 |
| 上游计划 | [plan.md](plan.md)（架构决策、方案比选与分阶段实施计划） |
| 适用模块 | `mall-common`、`mall-api-payment`、`mall-payment-service`、`mall-order-service`、`mall-refund-service`、`mall-gateway`、`user-ui`、`admin-ui` |
| 数据权威 | `backend/env/sql/dm8/schema.sql` |
| 约束基线 | [AGENTS.md](../../../../AGENTS.md)、[README.md 第 15 章](../../../../README.md#15-代码导览) |

---

## 1. 术语与渠道标识定义

| 标识 | `channel_code` | `PayType` 枚举 | `PayType.getType()` | 状态 | 说明 |
|---|---|---|---|---|---|
| **YunGouOS 微信支付** | `YUNGOUOS_WXPAY` | `PayType.YUNGOUOS_WXPAY` | `"云购OS微信"` | **主推启用** | 通过 YunGouOS 服务商通道发起微信 Native 扫码支付、查单、关单、退款 |
| **YunGouOS 支付宝** | `YUNGOUOS_ALIPAY` | `PayType.YUNGOUOS_ALIPAY` | `"云购OS支付宝"` | **主推启用** | 通过 YunGouOS 服务商通道发起支付宝 Native 扫码支付、查单、关单、退款 |
| **直连微信 V3（旧）** | `WXPAY` | `PayType.WXPAY`（`@Deprecated`） | `"微信"` | **已废弃（保留代码）** | 禁止新下单；仅保留历史订单查单、关单、退款与账单对账兼容 |
| **直连微信 V2（旧）** | `WXPAY`（V2 兼容入口） | — | — | **已废弃（保留代码）** | 原 `WxPayV2Controller` 标注 `@Deprecated`，不做物理删除 |
| **直连支付宝（旧）** | `ALIPAY` | `PayType.ALIPAY`（`@Deprecated`） | `"支付宝"` | **已废弃（保留代码）** | 禁止新下单；仅保留历史订单查单、关单、退款兼容 |
| **线下收款** | `OFFLINE` | — | — | **保留** | 管理员手工标记线下付款，无外部渠道调用 |

---

## 2. 需求条目（Functional & Non-Functional Requirements）

### 2.1 功能需求

| 编号 | 需求描述 | 优先级 | 对应验收 |
|---|---|---|---|
| **FR-01** | 管理端可在「支付渠道管理」中维护 `YUNGOUOS_WXPAY` 与 `YUNGOUOS_ALIPAY` 的商户号（`yungouos_mch_id`）、签名密钥（`yungouos_key`）、网关域名与回调基础地址（`config_params`），并支持密钥掩码（`******`）展示与保留原值更新 | P0 | AC-01 |
| **FR-02** | 原 `WXPAY`、`ALIPAY` 渠道标记为已废弃（`deprecated = '1'`, `channel_status = 'DISABLED'`），代码保留不删；管理端明确展示「已废弃」标识，用户端收银台不再展示已废弃渠道 | P0 | AC-02 |
| **FR-03** | 用户下单时可选择 `YUNGOUOS_WXPAY` 或 `YUNGOUOS_ALIPAY`；若请求传入已废弃或已禁用渠道，订单服务明确拒绝 | P0 | AC-03 |
| **FR-04** | 用户对未支付订单发起 YunGouOS 扫码支付（`POST /api/checkout/orders/{orderNo}/yungouos-pay`），后端复用/新建 `PaymentOrder`，调用 YunGouOS Native 接口返回二维码链接（`codeUrl`），前端渲染二维码并轮询支付状态 | P0 | AC-04 |
| **FR-05** | 支付服务提供 YunGouOS 支付异步回调接口（微信/支付宝），完成 MD5 验签、商户号与金额核对后，通过 `PaymentSuccessService` 幂等推进 `t_payment_deal` 与 `PAYMENT_SUCCEEDED` 事件，成功响应纯文本 `"SUCCESS"` | P0 | AC-05 |
| **FR-06** | 用户端主动查单（`GET /api/checkout/orders/{orderNo}/pay-query`）与管理端渠道查单接入 YunGouOS `getPayOrderInfo`，渠道已支付则同步推进本地成交 | P0 | AC-06 |
| **FR-07** | 订单超时关单（MQ 延迟消费 + `TimeoutOrderCloseScheduler`）接入 YunGouOS 查单与关单（`closeOrder`）；关单前确认已支付则补录成交、禁止误关 | P0 | AC-07 |
| **FR-08** | 退款服务通过 `PaymentChannelRefundApi` 支持 YunGouOS 渠道退款（`refundOrder`）、主动退款状态同步（`getRefundResult`）与退款异步回调（`POST /api/yungouos-pay/refund/notify`） | P0 | AC-08 |
| **FR-09** | 存量历史 `WXPAY` / `ALIPAY` 订单仍可正常执行查单、超时关单与渠道退款，不因旧渠道废弃而报错或丢失兼容 | P0 | AC-09 |
| **FR-10** | 网关路由与 `AuthInterceptor` 白名单正确放行 YunGouOS 支付与退款回调路径，非白名单路径保持原有鉴权 | P0 | AC-10 |
| **FR-11** | 管理端与用户端前端正常构建且逻辑测试通过 | P0 | AC-11 |

### 2.2 非功能与安全约束

| 编号 | 约束项 | 目标要求 |
|---|---|---|
| **NFR-01** | 支付成交唯一性 | 严守 `t_payment_deal(order_no, payment_no)` 双唯一不变量；回调与查单均只通过 `PaymentSuccessService` 推进成交，**禁止支付服务直接修改订单表** |
| **NFR-02** | 验签安全 | 异步回调必须严格执行 MD5 验签（使用常量时间比对 `MessageDigest.isEqual`）+ `mchId` 比对 + 分级金额一致校验；任何一项不通过直接拒绝并返回 `"FAIL"` |
| **NFR-03** | 凭据脱敏 | `yungouos_key` 严禁在 API 响应（管理端查询除外仅返回 `"******"`）、日志、异常栈中明文输出 |
| **NFR-04** | 金额精度 | 平台「分（Integer）」与 YunGouOS「元（String）」换算必须使用 `BigDecimal`，严禁浮点运算 |
| **NFR-05** | 独立客户端与 DDD 边界 | YunGouOS 客户端作为独立 HTTP 客户端落在 `mall-payment-service` 的 `infrastructure.gateway`，不得改成 Feign；`payment.domain` 保持零 Spring/MyBatis-Plus 依赖，ArchUnit 架构守护全部通过 |
| **NFR-06** | 代码保留原则 | 原有 `WxPay*`、`WxPayV2*`、`AliPay*` 类与测试不得删除，仅标注 `@Deprecated(forRemoval = false)` |

---

## 3. 业务规则（Business Rules）

| 编号 | 规则定义 |
|---|---|
| **BR-01** | **旧渠道废弃规则**：`t_payment_channel.deprecated = '1'` 表示已废弃渠道。对已废弃渠道：（1）用户端 `/api/payment-app/channels` 与 `/api/payment-app/list` 自动过滤不返回；（2）`CheckoutTxService` 创建新订单时校验渠道未废弃且 `ENABLED`，否则抛出 `BizException("该支付渠道已废弃或未启用")`；（3）管理端尝试将 `deprecated = '1'` 的渠道状态切为 `ENABLED` 时默认拒绝（如需应急回滚须先显式取消废弃标记）；（4）**历史订单查单、关单、退款读取渠道配置时不受 `deprecated` / `DISABLED` 限制**，确保售后与对账闭环不断裂。 |
| **BR-02** | **外部订单号（`out_trade_no`）映射规则**：YunGouOS 下单时 `out_trade_no` 传入平台 `PaymentOrder.paymentNo`（而非业务订单号 `orderNo`），并在 `attach` 中携带 `orderNo` 以便对账排障。支付回调与查单时按 `outTradeNo` 精确查找 `PaymentOrder`，再以该支付单绑定的 `channel`（`YUNGOUOS_WXPAY` 或 `YUNGOUOS_ALIPAY`）加载对应 `yungouos_mch_id` 与 `yungouos_key` 验签。 |
| **BR-03** | **同渠道活跃支付单复用规则**：与现有 `WxPayOrderService` 一致，同一业务订单在 `YUNGOUOS_WXPAY`（或 `YUNGOUOS_ALIPAY`）存在未过期的活跃 `PaymentOrder` 且已有 `code_url` 时直接复用返回；若跨渠道切换（如微信切支付宝），创建新的 `PaymentOrder`，首笔成交后由 `PaymentSuccessService` 关闭其它活跃支付尝试。 |
| **BR-04** | **金额换算与严格比对规则**：下单与退款金额：`fenToYuan(int fen) = BigDecimal.valueOf(fen).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString()`（要求 `fen > 0`）。回调金额：`yuanToFen(String yuan) = new BigDecimal(yuan.trim()).movePointRight(2).intValueExact()`。回调实付金额（分）必须**严格等于** `PaymentOrder.amount`，否则拒绝入账并记录告警日志。 |
| **BR-05** | **YunGouOS MD5 签名规则**：从待签名参数 `Map<String, String>` 中过滤掉 `sign` 键及值为 `null` 或空串的项 → 按键名 ASCII 字典序升序排列 → 拼接为 `k1=v1&k2=v2...&key={yungouos_key}` → UTF-8 编码做 MD5 → 转 32 位大写十六进制字符串。验签时使用 `MessageDigest.isEqual` 常量时间比对。 |
| **BR-06** | **关单前反查规则**：超时关单（`checkOrderStatus`）必须先查 `t_payment_deal` 与 YunGouOS `getPayOrderInfo`；若渠道返回 `payStatus = 1`（已支付），调用 `PaymentSuccessService` 补录成交，**严禁调用关单或关闭本地订单**；仅确认未支付时才调用 `closeOrder` 并关闭本地支付尝试。 |
| **BR-07** | **退款防超退与锁内提交规则**：沿用 `AGENTS.md 5.4`，退款额度冻结、状态推进与调用 `PaymentChannelRefundApi.executeRefund` 处于同一把分布式锁内；`out_refund_no` 传 `RefundOrder.refundNo`；`mall-payment-service` 不直接读写 `t_refund_*` 表，退款回调经 `mall-refund-service` 委托 `PaymentChannelRefundApi` 验签解析后由退款域回写状态。 |
| **BR-08** | **回调幂等与应答规则**：支付回调校验 `code = "1"` 后调用 `PaymentSuccessService.handleChannelPaymentSuccess(...)`，重复回调或已成交订单安全幂等返回纯文本 `"SUCCESS"`；验签失败、参数缺失、金额不匹配或内部异常返回 `"FAIL"`（触发 YunGouOS 按策略重试）。 |

---

## 4. 数据库设计（DM8 `schema.sql` 权威定义）

### 4.1 `t_payment_channel` 新增列

在 `backend/env/sql/dm8/schema.sql` 的 `t_payment_channel` 表中新增以下 3 列：

```sql
    deprecated           CHAR(1)      DEFAULT '0'       NOT NULL,
    yungouos_mch_id      VARCHAR(64),
    yungouos_key         VARCHAR(256),
```

列注释：

```sql
COMMENT ON COLUMN t_payment_channel.deprecated IS '是否已废弃：0-否，1-是（废弃渠道禁止新下单，仅保留历史订单兼容）';
COMMENT ON COLUMN t_payment_channel.yungouos_mch_id IS 'YunGouOS 商户号（微信/支付宝各自独立）';
COMMENT ON COLUMN t_payment_channel.yungouos_key IS 'YunGouOS 商户签名密钥（管理端掩码展示）';
```

> 说明：`config_params` JSON 沿用现有结构，存放 `{"domain":"https://api.yungouos.com","notifyUrl":"https://your-public-domain"}`（`domain` 默认 `https://api.yungouos.com`，`notifyUrl` 为公网回调根地址，服务端按渠道自动拼接 `/api/yungouos-pay/wxpay/notify`、`/api/yungouos-pay/alipay/notify` 或 `/api/yungouos-pay/refund/notify`）。

### 4.2 种子数据变更（`schema.sql`）

1. 原有 `WXPAY`、`ALIPAY` 渠道：保留记录，更新为 `channel_status = 'DISABLED'`、`deprecated = '1'`，`channel_desc` 补充 `"（已废弃，仅保留历史订单兼容）"`。
2. 新增两条 YunGouOS 渠道与两条默认支付应用：
   - 渠道 `YUNGOUOS_WXPAY`：名称 `"微信支付（YunGouOS）"`，`channel_status = 'ENABLED'`，`deprecated = '0'`，`sort_order = 1`，`config_params = '{"domain":"https://api.yungouos.com","notifyUrl":""}'`
   - 渠道 `YUNGOUOS_ALIPAY`：名称 `"支付宝（YunGouOS）"`，`channel_status = 'ENABLED'`，`deprecated = '0'`，`sort_order = 2`，`config_params = '{"domain":"https://api.yungouos.com","notifyUrl":""}'`
   - 默认应用 `YUNGOUOS_WX_NATIVE`（绑定 `YUNGOUOS_WXPAY`，`app_status = 'ENABLED'`）
   - 默认应用 `YUNGOUOS_ALI_NATIVE`（绑定 `YUNGOUOS_ALIPAY`，`app_status = 'ENABLED'`）

### 4.3 存量库无损迁移 SQL（不清空数据）

```sql
-- 1. 补齐列（执行前确认 USER_TAB_COLUMNS 中不存在）
ALTER TABLE t_payment_channel ADD deprecated CHAR(1) DEFAULT '0' NOT NULL;
ALTER TABLE t_payment_channel ADD yungouos_mch_id VARCHAR(64);
ALTER TABLE t_payment_channel ADD yungouos_key VARCHAR(256);

-- 2. 废弃旧直连渠道（保留原凭据用于历史订单查单/退款）
UPDATE t_payment_channel
SET channel_status = 'DISABLED',
    deprecated = '1',
    channel_desc = '微信直连支付（已废弃，仅保留历史订单兼容）'
WHERE channel_code = 'WXPAY';

UPDATE t_payment_channel
SET channel_status = 'DISABLED',
    deprecated = '1',
    channel_desc = '支付宝直连支付（已废弃，仅保留历史订单兼容）'
WHERE channel_code = 'ALIPAY';

-- 3. 新增 YunGouOS 渠道与默认应用（凭据上线前在管理后台补填）
INSERT INTO t_payment_channel (channel_name, channel_code, channel_status, deprecated, channel_desc, config_params, sort_order)
VALUES ('微信支付（YunGouOS）', 'YUNGOUOS_WXPAY', 'ENABLED', '0', 'YunGouOS 微信扫码支付渠道', '{"domain":"https://api.yungouos.com","notifyUrl":""}', 1);

INSERT INTO t_payment_channel (channel_name, channel_code, channel_status, deprecated, channel_desc, config_params, sort_order)
VALUES ('支付宝（YunGouOS）', 'YUNGOUOS_ALIPAY', 'ENABLED', '0', 'YunGouOS 支付宝扫码支付渠道', '{"domain":"https://api.yungouos.com","notifyUrl":""}', 2);
```

---

## 5. YunGouOS 外部协议对接规格

默认网关域名：`https://api.yungouos.com`（支持 `config_params.domain` 覆盖）。所有请求 `Content-Type: application/x-www-form-urlencoded; charset=UTF-8`，响应体为 JSON：`{"code": 0, "msg": "...", "data": ...}`（`code == 0` 表示成功）。

### 5.1 扫码下单（Native Pay）

| 渠道 | HTTP 方法与路径 | 核心请求参数（均参与签名，空值不传） | 成功返回 `data` |
|---|---|---|---|
| `YUNGOUOS_WXPAY` | `POST /api/pay/wxpay/nativePay` | `out_trade_no` (`paymentNo`), `total_fee` (元), `mch_id`, `body` (订单标题), `type` (`"1"` 返回二维码链接), `attach` (`orderNo`), `notify_url`, `sign` | 二维码链接字符串（如 `weixin://wxpay/bizpayurl?pr=...`） |
| `YUNGOUOS_ALIPAY` | `POST /api/pay/alipay/nativePay` | `out_trade_no` (`paymentNo`), `total_fee` (元), `mch_id`, `body` (订单标题), `type` (`"1"` 返回二维码链接), `attach` (`orderNo`), `notify_url`, `sign` | 支付宝二维码链接字符串（如 `https://qr.alipay.com/...`） |

### 5.2 主动查询支付订单

- **接口**：`GET /api/system/order/getPayOrderInfo`
- **请求参数**：`out_trade_no` (`paymentNo`), `mch_id`, `sign`
- **关键返回字段（`data`）**：
  - `payStatus`：`0` 未支付，`1` 已支付
  - `orderNo`：YunGouOS 平台单号
  - `payNo`：微信/支付宝官方交易流水号（优先记录为 `PaymentOrder.channelOrderNo`；若为空则回退记录 `orderNo`）
  - `money`：支付金额（元）
  - `payTime`：支付时间

### 5.3 关闭未支付订单

| 渠道 | HTTP 方法与路径 | 请求参数 |
|---|---|---|
| `YUNGOUOS_WXPAY` | `POST /api/pay/wxpay/closeOrder` | `out_trade_no` (`paymentNo`), `mch_id`, `sign` |
| `YUNGOUOS_ALIPAY` | `POST /api/pay/alipay/closeOrder` | `out_trade_no` (`paymentNo`), `mch_id`, `sign` |

### 5.4 发起订单退款

| 渠道 | HTTP 方法与路径 | 请求参数 | 关键返回字段（`data`） |
|---|---|---|---|
| `YUNGOUOS_WXPAY` | `POST /api/pay/wxpay/refundOrder` | `out_trade_no` (原 `paymentNo`), `mch_id`, `money` (退款金额元), `out_trade_refund_no` (`refundNo`), `refund_desc`, `notify_url`, `sign` | `refundNo`（YunGouOS 退款单号）、`refundMoney` |
| `YUNGOUOS_ALIPAY` | `POST /api/pay/alipay/refundOrder` | `out_trade_no` (原 `paymentNo`), `mch_id`, `money` (退款金额元), `out_trade_refund_no` (`refundNo`), `refund_desc`, `notify_url`, `sign` | `refundNo`（YunGouOS 退款单号）、`refundMoney` |

### 5.5 查询退款状态

| 渠道 | HTTP 方法与路径 | 请求参数 | 状态映射 |
|---|---|---|---|
| `YUNGOUOS_WXPAY` | `GET /api/pay/wxpay/getRefundResult` | `refund_no` (YunGouOS 退款单号或 `out_trade_refund_no`), `mch_id`, `sign` | `refundStatus == 1` → `SUCCESS`；`0` → `PROCESSING`；其余失败态 → `FAILED` |
| `YUNGOUOS_ALIPAY` | `GET /api/pay/alipay/getRefundResult` | `refund_no`, `mch_id`, `sign` | 同上 |

### 5.6 支付异步回调通知

- **方法**：`POST`（`application/x-www-form-urlencoded`）
- **回调字段**：`code`（`"1"` 为成功）、`orderNo`、`outTradeNo`（本系统 `paymentNo`）、`payNo`、`money`（元）、`mchId`、`payChannel`、`time`、`attach`（`orderNo`）、`openId`、`sign`
- **验签参与字段**：按 YunGouOS 官方规范取回调中非空固定签名字段（`code`, `orderNo`, `outTradeNo`, `payNo`, `money`, `mchId`）进行 ASCII 升序 + `&key=` MD5 校验。
- **应答报文**：处理成功（含幂等重入）返回纯文本 `SUCCESS`；失败返回 `FAIL`。

---

## 6. 后端接口契约与路由变更

### 6.1 新增对外 REST 接口

| 服务 | 方法与路径 | 鉴权 | 说明 |
|---|---|---|---|
| `mall-order-service` | `POST /api/checkout/orders/{orderNo}/yungouos-pay` | 用户登录（非管理员） | 根据订单当前 `paymentType`（`云购OS微信` / `云购OS支付宝`）发起 YunGouOS Native 扫码下单，返回 `R<YunGouOsPayVO>` |
| `mall-payment-service` | `POST /api/yungouos-pay/wxpay/notify` | 白名单放行（MD5 验签） | YunGouOS 微信支付异步回调，返回纯文本 `SUCCESS` / `FAIL` |
| `mall-payment-service` | `POST /api/yungouos-pay/alipay/notify` | 白名单放行（MD5 验签） | YunGouOS 支付宝异步回调，返回纯文本 `SUCCESS` / `FAIL` |
| `mall-refund-service` | `POST /api/yungouos-pay/refund/notify` | 白名单放行（MD5 验签） | YunGouOS 退款异步回调，委托 `PaymentChannelRefundApi` 验签后回写退款单状态，返回 `SUCCESS` / `FAIL` |

`YunGouOsPayVO` 响应结构：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "orderNo": "ORD20261201...",
    "paymentNo": "PMO20261201...",
    "channelCode": "YUNGOUOS_WXPAY",
    "codeUrl": "weixin://wxpay/bizpayurl?pr=xxxx",
    "expireTime": "2026-12-01 10:05:00"
  }
}
```

### 6.2 内部接口扩展（`/internal/payment/**`）

- `PaymentCheckoutApi` 新增：`YunGouOsPayVO createYunGouOsNative(String orderNo, String channelCode)`
- `PaymentInternalController` 新增：`POST /internal/payment/checkout/yungouos-native/{orderNo}?channelCode=...`
- `PaymentChannelRefundApi` 新增：`ChannelRefundSyncResult processYunGouOsRefundNotify(Map<String, String> params)`

### 6.3 网关路由与鉴权白名单

1. **`mall-gateway`（`application.yml` & `backend/nacos/config/mall-gateway.yaml`）**：
   - `mall-refund-service` 路由（最优先）追加：`/api/yungouos-pay/refund/notify`
   - `mall-payment-service` 路由追加：`/api/yungouos-pay/**`
2. **`AuthInterceptor.isPublic`（`mall-common`）**：
   - 显式放行：
     - `/api/yungouos-pay/wxpay/notify`
     - `/api/yungouos-pay/alipay/notify`
     - `/api/yungouos-pay/refund/notify`

---

## 7. DDD 分层与类职责清单（`mall-payment-service`）

严格遵循 `interfaces → application → domain ← infrastructure`：

- **`domain`（零 Spring/MyBatis-Plus 依赖）**：
  - `cc.ivera.payment.domain.gateway.YunGouOsChannelGateway`：定义 YunGouOS 渠道抽象端口（`nativePay`、`queryOrder`、`closeOrder`、`refundOrder`、`queryRefund`、`verifyNotifySign`）。
  - `cc.ivera.payment.domain.policy.YunGouOsSignPolicy` & `YunGouOsAmountPolicy`（或工具类）：纯 Java MD5 签名/验签算法与 `BigDecimal` 分/元换算规则。
- **`application`**：
  - `cc.ivera.payment.application.YunGouOsPayService`（接口，继承 `ChannelPaymentQueryHandler`）
  - `cc.ivera.payment.application.impl.YunGouOsPayServiceImpl`：编排 Native 下单、支付回调、查单同步、超时关单、渠道退款与退款同步；使用 `@DistributedLock(key = "'payment:order:' + #orderNo")` 与 `PaymentSuccessService`。
  - 注册到 `ChannelPaymentQueryDispatcher`、`ChannelOrderStatusDispatcher`。
- **`infrastructure`**：
  - `cc.ivera.payment.infrastructure.gateway.YunGouOsHttpClient`：基于 JDK 21 `HttpClient` 实现表单提交、超时控制（connect 3s / read 10s）、脱敏日志。
  - `cc.ivera.payment.infrastructure.gateway.YunGouOsChannelGatewayImpl`：实现 `YunGouOsChannelGateway`。
  - 更新 `PaymentChannelRefundInternalApiAdapter`、`PaymentCheckoutInternalApiAdapter`、`PaymentConfigLoader`、`PaymentChannelPO`/`Converter`/`Mapper`。
- **`interfaces`**：
  - `cc.ivera.payment.interfaces.YunGouOsPayController`：承载 `/api/yungouos-pay/wxpay/notify`、`/api/yungouos-pay/alipay/notify`。
  - 原 `WxPayController`、`WxPayV2Controller`、`AliPayController` 标注 `@Deprecated(forRemoval = false)`。

---

## 8. 前端交互与页面契约

### 8.1 用户商城（`user-ui`）

1. **结算选支付方式**：调用 `GET /api/payment-app/channels` 获取启用且未废弃的渠道（默认展示「微信支付（YunGouOS）」与「支付宝（YunGouOS）」）。
2. **扫码支付弹窗**：
   - `user-ui/src/api/checkout.js` 新增 `yungouosPay: (orderNo) => request.post(\`/api/checkout/orders/\${orderNo}/yungouos-pay\`)`。
   - 对 `paymentType` 为 `云购OS微信` / `云购OS支付宝` 的未支付订单，点击「立即支付」调用 `yungouosPay(orderNo)`，拿到 `codeUrl` 后使用现有 `QRCodeCanvas` 渲染二维码（按渠道展示「请使用微信扫一扫」或「请使用支付宝扫一扫」），每 3 秒轮询 `GET /api/checkout/orders/{orderNo}/pay-query`，支付成功后跳转 `/success`。
   - 对历史旧渠道订单（`微信` / `支付宝`）：保留原展示与查单能力，或在支付按钮处提示「该订单使用已废弃渠道，请重新下单或联系客服」。

### 8.2 管理后台（`admin-ui`）

1. **渠道列表（`PaymentConfig.jsx`）**：
   - 当 `row.deprecated === true`（或 `'1'`）时，展示灰色 `Tag`「已废弃」，并在状态切换按钮处禁用启用操作（附 Tooltip：「已废弃渠道禁止重新启用，仅保留历史订单兼容」）。
2. **渠道编辑表单**：
   - 当 `channelCode` 为 `YUNGOUOS_WXPAY` 或 `YUNGOUOS_ALIPAY` 时，展示 YunGouOS 专属配置项：
     - `yungouosMchId`（YunGouOS 商户号）
     - `yungouosKey`（YunGouOS 商户签名密钥，密码框，编辑时显示 `******`，未修改则保留原值）
     - `configParams`（JSON：`domain` 默认 `https://api.yungouos.com`，`notifyUrl` 回调域名）
   - 保留原有 `WXPAY` / `ALIPAY` 表单字段用于查看历史配置。

---

## 9. 测试矩阵与验收用例（Acceptance Criteria）

### 9.1 验收用例清单

| 编号 | 场景 | 预期结果 |
|---|---|---|
| **AC-01** | 管理端配置 `YUNGOUOS_WXPAY` 与 `YUNGOUOS_ALIPAY` 商户号与密钥并保存、刷新缓存 | 列表与详情查询返回 `yungouosKey = "******"`；二次编辑不改密钥回传 `"******"` 时数据库原密钥不被覆盖 |
| **AC-02** | 查询渠道列表（管理端 vs 用户端） | 管理端可见 `WXPAY`/`ALIPAY` 带「已废弃」标识且默认禁用；用户端 `/api/payment-app/channels` 仅返回未废弃的启用渠道 |
| **AC-03** | 使用 `YUNGOUOS_WXPAY` 与废弃渠道 `WXPAY` 分别提交下单 | `YUNGOUOS_WXPAY` 下单成功；`WXPAY` 被 `CheckoutTxService` 拒绝并返回明确错误 |
| **AC-04** | 调用 `POST /api/checkout/orders/{orderNo}/yungouos-pay` 发起扫码支付 | 生成 `PaymentOrder`（`out_trade_no = paymentNo`），调用 YunGouOS 返回 `codeUrl`；同渠道重复点击复用活跃支付单与 `codeUrl` |
| **AC-05** | 模拟 YunGouOS 支付异步回调（正常、篡改签名、金额不匹配、重复回调） | 正常回调验签通过 → 写 `t_payment_deal` 并发送 `PAYMENT_SUCCEEDED` 事件 → 返回 `"SUCCESS"`；篡改签名或金额不匹配返回 `"FAIL"` 且不入账；重复回调幂等返回 `"SUCCESS"` |
| **AC-06** | 用户端/管理端主动查单（未支付 vs 已支付） | 渠道已支付时同步推进本地成交并返回 `PAID`；未支付返回 `NOTPAY` |
| **AC-07** | 超时关单（未支付 vs 渠道已支付） | 未支付订单调用 `closeOrder` 并关闭本地支付尝试；若反查渠道已支付则补录成交，不误关单 |
| **AC-08** | 发起 YunGouOS 全额/部分退款、定时退款同步与退款异步回调 | 正确传 `money`（元）与 `out_trade_refund_no`（`refundNo`）；`getRefundResult` 与退款回调均能将退款单推进至 `SUCCESS` |
| **AC-09** | 对历史 `WXPAY`/`ALIPAY` 订单执行查单、关单与退款 | 原有代码路径正常路由执行，不受旧渠道废弃影响 |
| **AC-10** | 网关与鉴权拦截验证 | 无 Token 访问 `/api/yungouos-pay/*/notify` 放行并进入验签逻辑；无 Token 访问 `/api/checkout/orders/{orderNo}/yungouos-pay` 返回 401 |
| **AC-11** | 全量回归验证 | `backend: mvn clean test`、`user-ui: npm run test:logic && npm run build`、`admin-ui: npm run test:logic && npm run build` 全部通过 |

### 9.2 计划新增单测清单（零 Spring 上下文、零 DM8 依赖）

1. `YunGouOsSignPolicyTest`：ASCII 排序、空值过滤、大写 MD5、验签通过/密钥错误/参数篡改拒绝。
2. `YunGouOsAmountPolicyTest`：1 分→`"0.01"`、100 分→`"1.00"`、12345 分→`"123.45"`、反向元→分、非法金额/0/负数拒绝。
3. `YunGouOsPayServiceImplTest`：Native 下单复用与新建、回调验签/金额核对/成交推进、主动查单、超时关单防误关、退款提交与状态同步。
4. `PaymentChannelServiceImplTest`（扩展）：`yungouosKey` 掩码保护、废弃渠道禁止直接启用。
5. `AuthInterceptorTest`（扩展）：YunGouOS 支付与退款回调路径白名单验证。
6. 7 个领域 `*DomainArchitectureTest`：确保 `payment.domain` 与跨上下文依赖边界零违规。
