package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.AliPayService;
import cc.ivera.payment.application.PaymentInfoService;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.enums.PayType;
import cc.ivera.payment.domain.enums.alipay.AliPayTradeState;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.repository.PaymentDealRepository;
import cc.ivera.payment.application.dto.ChannelOrderQueryVO;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLock;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import cc.ivera.shared.infrastructure.util.JsonUtils;
import cc.ivera.shared.infrastructure.util.MoneyUtils;
import com.alipay.api.*;
import com.alipay.api.request.*;
import com.alipay.api.response.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.Map;

@Service
@Deprecated(forRemoval = false)
@Slf4j
public class AliPayServiceImpl implements AliPayService {

    private static final String ALIPAY_REFUND_SUCCESS = "REFUND_SUCCESS";

    /**
     * 支付宝查单子错误码：交易不存在（从未发起支付，渠道侧无此单）。
     */
    private static final String ALIPAY_SUB_CODE_TRADE_NOT_EXIST = "ACQ.TRADE_NOT_EXIST";

    private final OrderPaymentApi orderInfoService;

    private final OrderStatusCommandApi orderStatusCommandApi;

    private final PaymentConfigGateway paymentConfigLoader;

    private final PaymentInfoService paymentInfoService;

    private final PaymentOrderService paymentOrderService;

    private final PaymentSuccessService paymentSuccessService;

    private final DistributedLockTemplate distributedLockTemplate;

    private final TransactionTemplate transactionTemplate;

    private final PaymentDealRepository paymentDealRepository;

    public AliPayServiceImpl(
        OrderPaymentApi orderInfoService,
        OrderStatusCommandApi orderStatusCommandApi,
        PaymentConfigGateway paymentConfigLoader,
        PaymentInfoService paymentInfoService,
        PaymentOrderService paymentOrderService,
        PaymentSuccessService paymentSuccessService,
        DistributedLockTemplate distributedLockTemplate,
        TransactionTemplate transactionTemplate,
        PaymentDealRepository paymentDealRepository
    ) {
        this.orderInfoService = orderInfoService;
        this.orderStatusCommandApi = orderStatusCommandApi;
        this.paymentConfigLoader = paymentConfigLoader;
        this.paymentInfoService = paymentInfoService;
        this.paymentOrderService = paymentOrderService;
        this.paymentSuccessService = paymentSuccessService;
        this.distributedLockTemplate = distributedLockTemplate;
        this.transactionTemplate = transactionTemplate;
        this.paymentDealRepository = paymentDealRepository;
    }

    @Override
    @DistributedLock(key = "'payment:ali:pagepay:' + #productId + ':default'", waitTimeMillis = 3000L)
    public String tradeCreate(Long productId) {
        return tradeCreate(productId, null);
    }

    @Override
    @DistributedLock(key = "'payment:ali:pagepay:' + #productId + ':' + (#paymentAppId == null ? 'default' : #paymentAppId)",
        waitTimeMillis = 3000L)
    public String tradeCreate(Long productId, Long paymentAppId) {
        return doTradeCreate(productId, paymentAppId);
    }

    private String doTradeCreate(Long productId, Long paymentAppId) {
        try {
            log.info("生成支付宝订单");
            PaymentAppConfig payConfig = resolveAliPayConfig(paymentAppId);
            OrderInfo orderInfo = orderInfoService.createOrReuseOrder(
                productId,
                PayType.ALIPAY.getType(),
                payConfig.getAppId(),
                PaymentConfigGateway.CHANNEL_ALIPAY
            );
            // V2：发起支付前创建支付单（临近过期拒绝）。
            cc.ivera.payment.domain.model.PaymentOrder paymentOrder = paymentOrderService.startPayment(orderInfo, PaymentConfigGateway.CHANNEL_ALIPAY);

            AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
            request.setNotifyUrl(required(payConfig.getAlipayNotifyUrl(), "支付宝notifyUrl未配置"));
            request.setReturnUrl(required(payConfig.getReturnUrl(), "支付宝returnUrl未配置"));

            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", orderInfo.getOrderNo());
            bizContent.put("total_amount", MoneyUtils.centsToYuan(orderInfo.getTotalFee()));
            bizContent.put("subject", orderInfo.getTitle());
            bizContent.put("product_code", "FAST_INSTANT_TRADE_PAY");
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayTradePagePayResponse response = buildAlipayClient(payConfig).pageExecute(request);
            if (response.isSuccess()) {
                log.info("支付宝下单成功，返回结果 ===> {}", response.getBody());
                paymentOrderService.markPaying(paymentOrder.getPaymentNo(), null);
                return response.getBody();
            }

            log.info("支付宝下单失败，返回码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getMsg());
            throw new BizException("创建支付宝支付交易失败：" + response.getSubMsg());
        } catch (AlipayApiException e) {
            log.error("创建支付宝支付交易失败", e);
            throw new BizException("创建支付宝支付交易失败", e);
        }
    }

    @Override
    @DistributedLock(key = "'payment:order:' + #orderNo", waitTimeMillis = 3000L)
    public String tradeCreateByOrderNo(String orderNo) {
        if (!StringUtils.hasText(orderNo)) {
            throw new BizException("订单号不能为空");
        }
        try {
            OrderInfo orderInfo = orderInfoService.getOrderByOrderNo(orderNo);
            if (orderInfo == null) {
                throw new BizException("订单不存在，orderNo=" + orderNo);
            }
            if (!PayType.ALIPAY.getType().equals(orderInfo.getPaymentType())) {
                throw new BizException("订单支付方式不是支付宝，orderNo=" + orderNo);
            }
            if (!OrderStatus.NOTPAY.getType().equals(orderInfo.getLegacyStatus())) {
                throw new BizException("订单当前状态不可支付：" + orderInfo.getLegacyStatus());
            }
            PaymentAppConfig payConfig = resolveAliPayConfigByOrderNo(orderNo);
            // V2：发起支付前创建支付单（临近过期在此拒绝）。
            cc.ivera.payment.domain.model.PaymentOrder paymentOrder = paymentOrderService.startPayment(orderInfo, PaymentConfigGateway.CHANNEL_ALIPAY);
            AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
            request.setNotifyUrl(required(payConfig.getAlipayNotifyUrl(), "支付宝notifyUrl未配置"));
            request.setReturnUrl(required(payConfig.getReturnUrl(), "支付宝returnUrl未配置"));
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", orderInfo.getOrderNo());
            bizContent.put("total_amount", MoneyUtils.centsToYuan(orderInfo.getTotalFee()));
            bizContent.put("subject", orderInfo.getTitle());
            bizContent.put("product_code", "FAST_INSTANT_TRADE_PAY");
            request.setBizContent(JsonUtils.toJson(bizContent));
            AlipayTradePagePayResponse response = buildAlipayClient(payConfig).pageExecute(request);
            if (!response.isSuccess()) {
                throw new BizException("创建支付宝支付交易失败：" + response.getSubMsg());
            }
            paymentOrderService.markPaying(paymentOrder.getPaymentNo(), null);
            return response.getBody();
        } catch (AlipayApiException e) {
            throw new BizException("创建支付宝支付交易失败", e);
        }
    }

    @Override
    public void processOrder(Map<String, String> params) {
        log.info("处理支付宝支付通知");

        String orderNo = params.get("out_trade_no");
        if (orderNo == null || orderNo.trim().isEmpty()) {
            throw new BizException("支付宝支付通知缺少商户订单号");
        }

        String notifyId = params.get("notify_id");
        // 订单级支付锁：同一订单的支付通知/查单/关单/支付单推进共用一把锁，避免并发写同一笔 t_payment_order。
        String lockKey = "payment:order:" + orderNo;

        distributedLockTemplate.execute(lockKey, 5000L, () -> {
            OrderInfo order = orderInfoService.getOrderByOrderNo(orderNo);
            if (order == null) {
                throw new BizException("支付宝支付通知对应订单不存在，orderNo=" + orderNo);
            }
            validateAliPayOrderNotify(order, params);
            transactionTemplate.executeWithoutResult(status ->
                doProcessAliPayNotifyInTransaction(order, params, notifyId));
        });
    }

    private void doProcessAliPayNotifyInTransaction(OrderInfo order, Map<String, String> params, String notifyId) {
        String orderNo = order.getOrderNo();
        log.info("支付宝支付通知加锁处理开始，orderNo={}, notifyId={}", orderNo, notifyId);

        // V2：统一支付成功处理器（支付单状态机 + 订单 CAS + 预占提交 + 异常冲正）。
        String tradeNo = params.get("trade_no");
        Integer paidAmount = MoneyUtils.yuanToCents(params.get("total_amount"));
        boolean firstSettled = paymentSuccessService.handlePaymentSuccess(
            order, PaymentConfigGateway.CHANNEL_ALIPAY, tradeNo, paidAmount);
        if (firstSettled) {
            paymentInfoService.createPaymentInfoForAliPay(params);
            log.info("支付宝支付通知处理完成，orderNo={}, notifyId={}", orderNo, notifyId);
        } else {
            log.info("支付宝支付通知幂等/冲正路径 ===> orderNo={}, notifyId={}", orderNo, notifyId);
        }
    }


    private void validateAliPayOrderNotify(OrderInfo orderInfo, Map<String, String> params) {
        if (!PayType.ALIPAY.getType().equals(orderInfo.getPaymentType())) {
            throw new BizException("支付宝支付通知支付类型不匹配，orderNo=" + orderInfo.getOrderNo());
        }

        String totalAmount = params.get("total_amount");
        if (totalAmount == null || totalAmount.trim().isEmpty()) {
            log.warn("支付宝支付通知缺少金额字段，跳过金额校验，orderNo={}", orderInfo.getOrderNo());
            return;
        }

        int notifyTotal = MoneyUtils.yuanToCents(totalAmount);
        if (!Integer.valueOf(notifyTotal).equals(orderInfo.getTotalFee())) {
            throw new BizException("支付宝支付通知金额与订单金额不一致，orderNo=" + orderInfo.getOrderNo());
        }
    }

    @Override
    public void cancelOrder(String orderNo) {
        distributedLockTemplate.execute("payment:order:" + orderNo, 5000L, () -> {
            // 关单前必须先查成交事实：支付刚刚成交但 MQ 尚未消费的窗口期内，order 状态仍为 NOTPAY，
            // 必须以 t_payment_deal 为权威，禁止"已收款却本地关单"。
            if (paymentDealRepository.existsByOrderNo(orderNo)) {
                log.info("cancelOrder 发现有效成交，跳过关单 orderNo={}", orderNo);
                return;
            }
            if (!OrderStatus.NOTPAY.getType().equals(orderInfoService.getOrderStatus(orderNo))) {
                log.info("订单当前状态不允许取消，orderNo={}", orderNo);
                return;
            }
            closeOrder(orderNo);
            boolean updated = orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CANCEL);
            if (!updated) {
                log.info("订单取消状态更新被忽略，orderNo={}", orderNo);
            }
        });
    }

    @Override
    public String queryOrder(String orderNo) {
        try {
            log.info("调用支付宝查单接口 ===> {}", orderNo);

            AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", orderNo);
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayTradeQueryResponse response = buildAlipayClient(resolveAliPayConfigByOrderNo(orderNo)).execute(request);
            if (response.isSuccess()) {
                log.info("支付宝查单成功，返回结果 ===> {}", response.getBody());
                return response.getBody();
            }

            log.info("支付宝查单失败，返回码 ===> {}, 子码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getSubCode(), response.getMsg());
            // ACQ.TRADE_NOT_EXIST 表示渠道侧从无此交易（从未发起支付），返回 body 由对账链路按"渠道无单"关单；
            // 其余失败（系统错误/限流等）状态不确定，返回 null 保持本地 NOTPAY 等待下轮对账，避免单边账。
            if (ALIPAY_SUB_CODE_TRADE_NOT_EXIST.equals(response.getSubCode())) {
                return response.getBody();
            }
            return null;
        } catch (AlipayApiException e) {
            log.error("调用支付宝查单接口失败", e);
            throw new BizException("查单接口调用失败", e);
        }
    }

    @Override
    public void checkOrderStatus(String orderNo) {
        log.warn("根据订单号核实支付宝订单状态 ===> {}", orderNo);

        String result = queryOrder(orderNo);
        if (result == null) {
            // 查单无法获得明确渠道状态时，绝不能直接关闭本地订单；保持 NOTPAY 等待下一轮对账，避免单边账。
            log.warn("支付宝查单未获得明确交易状态，本地订单保持未支付等待重试 ===> {}", orderNo);
            return;
        }

        Map<String, Object> resultMap = JsonUtils.toObjectMap(result);
        Map<String, Object> alipayTradeQueryResponse = JsonUtils.toObjectMap(resultMap.get("alipay_trade_query_response"));
        if (alipayTradeQueryResponse == null) {
            log.warn("支付宝查单响应缺少交易信息 ===> {}", orderNo);
            return;
        }

        String tradeStatus = (String) alipayTradeQueryResponse.get("trade_status");
        String subCode = (String) alipayTradeQueryResponse.get("sub_code");
        if (tradeStatus == null && ALIPAY_SUB_CODE_TRADE_NOT_EXIST.equals(subCode)) {
            // 渠道侧从无此交易（从未发起支付）：渠道无单可关（关单接口对不存在交易仅返回失败，不抛异常），
            // 直接走本地 V2 关单链路（CAS NOTPAY->CLOSED：关闭活跃支付单 + 释放预占库存）。
            distributedLockTemplate.execute("payment:order:" + orderNo, 5000L, () -> {
                log.warn("支付宝核实渠道无此交易（从未发起支付），本地订单超时关单 ===> {}", orderNo);
                closeOrder(orderNo);
                orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
            });
            return;
        }

        if (AliPayTradeState.NOTPAY.getType().equals(tradeStatus)) {
            distributedLockTemplate.execute("payment:order:" + orderNo, 5000L, () -> {
                log.warn("支付宝核实订单未支付，执行关单 ===> {}", orderNo);
                closeOrder(orderNo);
                orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
            });
            return;
        }

        if (AliPayTradeState.SUCCESS.getType().equals(tradeStatus)) {
            log.warn("支付宝核实订单已支付 ===> {}", orderNo);
            // V2：查单确认支付成功也走统一支付成功处理器；handlePaymentSuccess 内的行锁 + CAS
            // 须在事务内生效，用分布式锁 + transactionTemplate 包裹，与微信侧 checkOrderStatus 对齐。
            String tradeNo = (String) alipayTradeQueryResponse.get("trade_no");
            String totalAmount = (String) alipayTradeQueryResponse.get("total_amount");
            Integer paidAmount = totalAmount == null ? null : MoneyUtils.yuanToCents(totalAmount);
            distributedLockTemplate.execute("payment:order:" + orderNo, 5000L, () -> {
                OrderInfo order = orderInfoService.getOrderByOrderNo(orderNo);
                if (order == null) {
                    throw new BizException("支付宝查单同步对应订单不存在，orderNo=" + orderNo);
                }
                transactionTemplate.executeWithoutResult(status -> {
                    boolean firstSettled = paymentSuccessService.handlePaymentSuccess(
                        order, PaymentConfigGateway.CHANNEL_ALIPAY, tradeNo, paidAmount);
                    if (firstSettled) {
                        paymentInfoService.createPaymentInfoForAliPay(alipayTradeQueryResponse);
                    }
                });
            });
        }
    }

    @Override
    public ChannelOrderQueryVO queryAndSyncStatus(String orderNo) {
        OrderInfo orderInfo = orderInfoService.getOrderByOrderNo(orderNo);
        if (orderInfo == null) {
            throw new BizException("订单不存在，orderNo=" + orderNo);
        }
        if (!PayType.ALIPAY.getType().equals(orderInfo.getPaymentType())) {
            throw new BizException("订单不是支付宝订单，orderNo=" + orderNo);
        }

        String localStatusBefore = orderInfo.getLegacyStatus();

        String body = queryOrder(orderNo);
        String tradeStatus = null;
        String tradeStatusDesc;
        if (body == null) {
            // 查单无法获得明确渠道状态：本地状态保持，等待重试，避免单边账。
            tradeStatusDesc = "渠道查询无明确结果，请稍后重试";
            log.info("支付宝管理端查单无明确结果，本地状态保持，orderNo={}", orderNo);
        } else {
            Map<String, Object> resultMap = JsonUtils.toObjectMap(body);
            Map<String, Object> alipayTradeQueryResponse = JsonUtils.toObjectMap(resultMap.get("alipay_trade_query_response"));
            if (alipayTradeQueryResponse == null) {
                tradeStatusDesc = "渠道响应缺少交易信息";
            } else {
                tradeStatus = (String) alipayTradeQueryResponse.get("trade_status");
                String subCode = (String) alipayTradeQueryResponse.get("sub_code");
                if (tradeStatus == null && ALIPAY_SUB_CODE_TRADE_NOT_EXIST.equals(subCode)) {
                    // 渠道侧从无此交易（从未发起支付）：仅展示，不关单（关单由超时对账/强制关单负责）。
                    tradeStatusDesc = "渠道无此交易（从未发起支付）";
                } else if (AliPayTradeState.SUCCESS.getType().equals(tradeStatus)) {
                    tradeStatusDesc = "交易支付成功";
                    // V2：查单确认支付成功走统一支付成功处理器（幂等）；handlePaymentSuccess 内的行锁 + CAS
                    // 须在事务内生效，用分布式锁 + transactionTemplate 包裹，与微信侧 queryAndSyncStatus 对齐。
                    String tradeNo = (String) alipayTradeQueryResponse.get("trade_no");
                    String totalAmount = (String) alipayTradeQueryResponse.get("total_amount");
                    Integer paidAmount = totalAmount == null ? null : MoneyUtils.yuanToCents(totalAmount);
                    distributedLockTemplate.execute("payment:order:" + orderNo, 5000L, () -> {
                        OrderInfo currentOrder = orderInfoService.getOrderByOrderNo(orderNo);
                        if (currentOrder == null) {
                            throw new BizException("支付宝查单同步对应订单不存在，orderNo=" + orderNo);
                        }
                        transactionTemplate.executeWithoutResult(status -> {
                            boolean firstSettled = paymentSuccessService.handlePaymentSuccess(
                                currentOrder, PaymentConfigGateway.CHANNEL_ALIPAY, tradeNo, paidAmount);
                            if (firstSettled) {
                                paymentInfoService.createPaymentInfoForAliPay(alipayTradeQueryResponse);
                            }
                        });
                    });
                } else if (AliPayTradeState.FINISHED.getType().equals(tradeStatus)) {
                    tradeStatusDesc = "交易结束，不可退款";
                } else if (AliPayTradeState.CLOSED.getType().equals(tradeStatus)) {
                    tradeStatusDesc = "交易已关闭";
                } else {
                    tradeStatusDesc = "未支付";
                }
            }
        }

        ChannelOrderQueryVO vo = new ChannelOrderQueryVO();
        vo.setOrderNo(orderNo);
        vo.setChannelCode(PaymentConfigGateway.CHANNEL_ALIPAY);
        vo.setChannelTradeState(tradeStatus == null ? "UNKNOWN" : tradeStatus);
        vo.setChannelTradeStateDesc(tradeStatusDesc);
        vo.setLocalOrderStatusBefore(localStatusBefore);
        vo.setLocalOrderStatusAfter(orderInfoService.getOrderStatus(orderNo));
        vo.setLocalPayStatusAfter(orderInfoService.getOrderByOrderNo(orderNo).getPayStatus());
        vo.setSynced(!String.valueOf(localStatusBefore).equals(String.valueOf(vo.getLocalOrderStatusAfter())));
        vo.setChannelRawBody(body);
        return vo;
    }

    @Override
    public ChannelRefundResult executeRefund(ChannelRefundCommand command) {
        try {
            if (command == null) {
                throw new BizException("退款申请单不能为空");
            }

            log.info("调用支付宝退款API, refundNo = {}", command.getRefundNo());

            AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", command.getOrderNo());
            bizContent.put("out_request_no", command.getRefundNo());
            bizContent.put("refund_amount", MoneyUtils.centsToYuan(command.getRefundAmount()));
            bizContent.put("refund_reason", command.getReason());
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayTradeRefundResponse response = buildAlipayClient(resolveAliPayConfigByOrderNo(command.getOrderNo())).execute(request);
            if (response.isSuccess()) {
                log.info("支付宝退款成功，返回结果 ===> {}", response.getBody());
                return ChannelRefundResult.success(response.getTradeNo(), response.getBody());
            }

            log.info("支付宝退款失败，返回码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getMsg());
            return ChannelRefundResult.failed(response.getBody(), response.getSubMsg());
        } catch (AlipayApiException e) {
            log.error("调用支付宝退款接口失败", e);
            throw new BizException("创建支付宝退款申请失败", e);
        }
    }

    @Override
    public ChannelRefundStatus queryRefund(ChannelRefundQuery query) {
        AlipayTradeFastpayRefundQueryResponse response = executeRefundQuery(query);
        if (response == null) {
            return null;
        }

        ChannelRefundStatus status = new ChannelRefundStatus();
        status.setChannelStatus(response.getRefundStatus());
        status.setState(mapAliPayRefundState(response.getRefundStatus()));
        status.setRawBody(response.getBody());
        status.setTotalFee(parseYuanToCents(response.getTotalAmount()));
        status.setRefundAmount(parseYuanToCents(response.getRefundAmount()));
        status.setChannelRefundId(response.getTradeNo());
        return status;
    }

    @Override
    public ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query) {
        AlipayTradeFastpayRefundQueryResponse response = executeRefundQuery(query);
        if (response == null) {
            throw new BizException("支付宝退款查询无结果");
        }

        String channelStatus = response.getRefundStatus();
        if (channelStatus == null || channelStatus.trim().isEmpty()) {
            log.info("支付宝退款查询暂未返回可同步状态，refundNo={}", query.getRefundNo());
        }

        return ChannelRefundSyncResult.of(
            firstNonBlank(response.getOutTradeNo(), query.getOrderNo()),
            firstNonBlank(response.getOutRequestNo(), query.getRefundNo()),
            response.getTradeNo(),
            channelStatus,
            mapAliPayRefundState(channelStatus),
            response.getBody(),
            parseYuanToCents(response.getTotalAmount()),
            parseYuanToCents(response.getRefundAmount()));
    }

    @Override
    public String queryBill(String billDate, String type) {
        try {
            AlipayDataDataserviceBillDownloadurlQueryRequest request = new AlipayDataDataserviceBillDownloadurlQueryRequest();
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("bill_type", type);
            bizContent.put("bill_date", billDate);
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayDataDataserviceBillDownloadurlQueryResponse response = buildAlipayClient(resolveAliPayConfig(null)).execute(request);
            if (!response.isSuccess()) {
                log.info("支付宝申请账单失败，返回码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getMsg());
                throw new BizException("申请支付宝账单失败");
            }

            log.info("支付宝申请账单成功，返回结果 ===> {}", response.getBody());
            Map<String, Object> resultMap = JsonUtils.toObjectMap(response.getBody());
            Map<String, Object> billDownloadurlResponse = JsonUtils.toObjectMap(
                resultMap.get("alipay_data_dataservice_bill_downloadurl_query_response"));
            if (billDownloadurlResponse == null) {
                throw new BizException("申请支付宝账单失败");
            }

            String billDownloadUrl = (String) billDownloadurlResponse.get("bill_download_url");
            if (billDownloadUrl == null || billDownloadUrl.trim().isEmpty()) {
                throw new BizException("申请支付宝账单失败");
            }
            return billDownloadUrl;
        } catch (AlipayApiException e) {
            log.error("调用支付宝账单接口失败", e);
            throw new BizException("申请支付宝账单失败", e);
        }
    }

    private void closeOrder(String orderNo) {
        try {
            log.info("调用支付宝关单接口，订单号 ===> {}", orderNo);

            AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", orderNo);
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayTradeCloseResponse response = buildAlipayClient(resolveAliPayConfigByOrderNo(orderNo)).execute(request);
            if (response.isSuccess()) {
                log.info("支付宝关单成功，返回结果 ===> {}", response.getBody());
            } else {
                log.info("支付宝关单失败，返回码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getMsg());
            }
        } catch (AlipayApiException e) {
            log.error("调用支付宝关单接口失败", e);
            throw new BizException("关单接口调用失败", e);
        }
    }

    private AlipayTradeFastpayRefundQueryResponse executeRefundQuery(ChannelRefundQuery query) {
        if (query == null) {
            throw new BizException("退款查询参数不能为空");
        }
        try {
            log.info("调用支付宝退款查询接口 ===> {}", query.getRefundNo());

            AlipayTradeFastpayRefundQueryRequest request = new AlipayTradeFastpayRefundQueryRequest();
            Map<String, Object> bizContent = new HashMap<>();
            bizContent.put("out_trade_no", query.getOrderNo());
            bizContent.put("out_request_no", query.getRefundNo());
            request.setBizContent(JsonUtils.toJson(bizContent));

            AlipayTradeFastpayRefundQueryResponse response = buildAlipayClient(resolveAliPayConfigByOrderNo(query.getOrderNo())).execute(request);
            if (response.isSuccess()) {
                log.info("支付宝退款查询成功，返回结果 ===> {}", response.getBody());
                return response;
            }

            log.info("支付宝退款查询失败，返回码 ===> {}, 返回描述 ===> {}", response.getCode(), response.getMsg());
            return null;
        } catch (AlipayApiException e) {
            log.error("调用支付宝退款查询接口失败", e);
            throw new BizException("退款查询接口调用失败", e);
        }
    }

    private PaymentAppConfig resolveAliPayConfig(Long paymentAppId) {
        PaymentAppConfig config = paymentAppId == null
            ? paymentConfigLoader.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_ALIPAY)
            : paymentConfigLoader.getRequiredAppConfig(paymentAppId);
        if (config == null) {
            throw new BizException("支付宝渠道未配置或未启用");
        }
        if (!PaymentConfigGateway.CHANNEL_ALIPAY.equals(config.getChannelCode())) {
            throw new BizException("支付应用不是支付宝渠道");
        }
        return config;
    }

    private PaymentAppConfig resolveAliPayConfigByOrderNo(String orderNo) {
        OrderInfo orderInfo = orderInfoService.getOrderByOrderNo(orderNo);
        return resolveAliPayConfig(orderInfo == null ? null : orderInfo.getPaymentAppId());
    }

    private AlipayClient buildAlipayClient(PaymentAppConfig payConfig) throws AlipayApiException {
        AlipayConfig alipayConfig = new AlipayConfig();
        alipayConfig.setServerUrl(required(payConfig.getGatewayUrl(), "支付宝gatewayUrl未配置"));
        alipayConfig.setAppId(required(payConfig.getAlipayAppId(), "支付宝appId未配置"));
        alipayConfig.setPrivateKey(required(payConfig.getMerchantPrivateKey(), "支付宝merchantPrivateKey未配置"));
        alipayConfig.setFormat(AlipayConstants.FORMAT_JSON);
        alipayConfig.setCharset(AlipayConstants.CHARSET_UTF8);
        alipayConfig.setAlipayPublicKey(required(payConfig.getAlipayPublicKey(), "支付宝alipayPublicKey未配置"));
        alipayConfig.setSignType(AlipayConstants.SIGN_TYPE_RSA2);
        return new DefaultAlipayClient(alipayConfig);
    }

    private String required(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new BizException(message);
        }
        return value.trim();
    }

    private ChannelRefundState mapAliPayRefundState(String channelStatus) {
        if (ALIPAY_REFUND_SUCCESS.equals(channelStatus)) {
            return ChannelRefundState.SUCCESS;
        }
        return ChannelRefundState.UNKNOWN;
    }

    private String firstNonBlank(String primary, String fallback) {
        return primary == null || primary.trim().isEmpty() ? fallback : primary;
    }

    private Integer parseYuanToCents(String amount) {
        if (amount == null || amount.trim().isEmpty()) {
            return null;
        }
        return MoneyUtils.yuanToCents(amount);
    }
}
