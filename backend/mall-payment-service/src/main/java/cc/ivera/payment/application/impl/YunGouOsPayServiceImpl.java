package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.YunGouOsPayService;
import cc.ivera.payment.application.dto.ChannelOrderQueryVO;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.YunGouOsPayVO;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.enums.PayType;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.YunGouOsChannelGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.payment.domain.policy.YunGouOsAmountPolicy;
import cc.ivera.payment.domain.policy.YunGouOsSignPolicy;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLock;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;

/**
 * YunGouOS 聚合支付应用服务实现：复用本地 1:N PaymentOrder、t_payment_deal 双唯一与 Outbox 事件体系。
 */
@Service
@Slf4j
public class YunGouOsPayServiceImpl implements YunGouOsPayService {

    private static final String NOTIFY_PATH_WXPAY = "/api/yungouos-pay/wxpay/notify";
    private static final String NOTIFY_PATH_ALIPAY = "/api/yungouos-pay/alipay/notify";
    private static final String NOTIFY_PATH_REFUND = "/api/yungouos-pay/refund/notify";

    private final OrderPaymentApi orderPaymentApi;
    private final OrderStatusCommandApi orderStatusCommandApi;
    private final PaymentOrderService paymentOrderService;
    private final PaymentOrderRepository paymentOrderRepository;
    private final PaymentConfigGateway paymentConfigGateway;
    private final PaymentSuccessService paymentSuccessService;
    private final YunGouOsChannelGateway yunGouOsChannelGateway;
    private final DistributedLockTemplate distributedLockTemplate;

    public YunGouOsPayServiceImpl(OrderPaymentApi orderPaymentApi,
                                  OrderStatusCommandApi orderStatusCommandApi,
                                  PaymentOrderService paymentOrderService,
                                  PaymentOrderRepository paymentOrderRepository,
                                  PaymentConfigGateway paymentConfigGateway,
                                  PaymentSuccessService paymentSuccessService,
                                  YunGouOsChannelGateway yunGouOsChannelGateway,
                                  DistributedLockTemplate distributedLockTemplate) {
        this.orderPaymentApi = orderPaymentApi;
        this.orderStatusCommandApi = orderStatusCommandApi;
        this.paymentOrderService = paymentOrderService;
        this.paymentOrderRepository = paymentOrderRepository;
        this.paymentConfigGateway = paymentConfigGateway;
        this.paymentSuccessService = paymentSuccessService;
        this.yunGouOsChannelGateway = yunGouOsChannelGateway;
        this.distributedLockTemplate = distributedLockTemplate;
    }

    @Override
    @DistributedLock(key = "'payment:order:' + #orderNo", waitTimeMillis = 3000L)
    public YunGouOsPayVO nativePayByOrderNo(String orderNo, String channelCode) {
        if (!StringUtils.hasText(orderNo)) {
            throw new BizException("订单号不能为空");
        }
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null) {
            throw new BizException("订单不存在，orderNo=" + orderNo);
        }
        if (!OrderStatus.NOTPAY.getType().equals(order.getLegacyStatus())) {
            throw new BizException("订单当前状态不可支付：" + order.getLegacyStatus());
        }

        String resolvedChannel = resolveYunGouOsChannel(order, channelCode);
        PaymentAppConfig payConfig = resolveAppConfig(order, resolvedChannel);
        if (payConfig.isDeprecated()) {
            throw new BizException("该支付渠道已废弃，禁止发起新支付");
        }

        PaymentOrder paymentOrder = paymentOrderService.startPayment(order, resolvedChannel);
        if (StringUtils.hasText(paymentOrder.getCodeUrl())) {
            return buildPayVO(order.getOrderNo(), paymentOrder, resolvedChannel, paymentOrder.getCodeUrl());
        }

        String totalFeeYuan = YunGouOsAmountPolicy.fenToYuan(order.getTotalFee());
        String notifyUrl = buildNotifyUrl(payConfig,
            PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(resolvedChannel) ? NOTIFY_PATH_ALIPAY : NOTIFY_PATH_WXPAY);
        String body = StringUtils.hasText(order.getTitle()) ? order.getTitle() : ("订单" + order.getOrderNo());

        String codeUrl = yunGouOsChannelGateway.nativePay(
            payConfig,
            resolvedChannel,
            paymentOrder.getPaymentNo(),
            totalFeeYuan,
            body,
            order.getOrderNo(),
            notifyUrl
        );

        paymentOrderService.markPaying(paymentOrder.getPaymentNo(), codeUrl);
        orderPaymentApi.saveCodeUrl(order.getOrderNo(), codeUrl);
        return buildPayVO(order.getOrderNo(), paymentOrder, resolvedChannel, codeUrl);
    }

    @Override
    public boolean processPayNotify(String expectedChannelCode, Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            log.warn("YunGouOS 支付回调参数为空，channel={}", expectedChannelCode);
            return false;
        }
        String code = params.get("code");
        String outTradeNo = params.get("outTradeNo");
        String mchId = params.get("mchId");
        String money = params.get("money");
        String payNo = params.get("payNo");
        String ygOrderNo = params.get("orderNo");

        if (!StringUtils.hasText(outTradeNo) || !StringUtils.hasText(mchId) || !StringUtils.hasText(money)) {
            log.warn("YunGouOS 支付回调缺少关键字段，channel={}, outTradeNo={}, mchId={}", expectedChannelCode, outTradeNo, mchId);
            return false;
        }

        PaymentOrder paymentOrder = paymentOrderRepository.findByPaymentNo(outTradeNo);
        if (paymentOrder == null) {
            log.warn("YunGouOS 支付回调未找到对应支付单，outTradeNo={}", outTradeNo);
            return false;
        }

        String channelCode = StringUtils.hasText(expectedChannelCode) ? expectedChannelCode : paymentOrder.getChannel();
        if (!Objects.equals(channelCode, paymentOrder.getChannel())) {
            log.warn("YunGouOS 支付回调渠道不匹配，expected={}, actual={}, paymentNo={}", channelCode, paymentOrder.getChannel(), outTradeNo);
            return false;
        }

        OrderInfo order = orderPaymentApi.getOrderByOrderNo(paymentOrder.getOrderNo());
        PaymentAppConfig payConfig = resolveAppConfig(order, channelCode);

        if (!Objects.equals(mchId.trim(), payConfig.getYungouosMchId())) {
            log.warn("YunGouOS 支付回调商户号不匹配，callbackMchId={}, configMchId={}, paymentNo={}",
                mchId, payConfig.getYungouosMchId(), outTradeNo);
            return false;
        }

        if (!YunGouOsSignPolicy.verifyPayNotify(params, payConfig.getYungouosKey())) {
            log.warn("YunGouOS 支付回调验签失败，paymentNo={}, channel={}", outTradeNo, channelCode);
            return false;
        }

        if (!"1".equals(code)) {
            log.info("YunGouOS 支付回调状态非成功，忽略，code={}, paymentNo={}", code, outTradeNo);
            return true;
        }

        int paidFen;
        try {
            paidFen = YunGouOsAmountPolicy.yuanToFen(money);
        } catch (IllegalArgumentException e) {
            log.warn("YunGouOS 支付回调金额格式非法，money={}, paymentNo={}", money, outTradeNo);
            return false;
        }

        if (paymentOrder.getRequestAmount() != null && !Objects.equals(paymentOrder.getRequestAmount(), paidFen)) {
            log.error("YunGouOS 支付回调金额不一致，拒绝入账！paymentNo={}, expectedFen={}, callbackFen={}",
                outTradeNo, paymentOrder.getRequestAmount(), paidFen);
            return false;
        }

        String channelOrderNo = StringUtils.hasText(payNo) ? payNo : ygOrderNo;
        String orderNo = paymentOrder.getOrderNo();
        distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
            if (order != null) {
                paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen);
            } else {
                paymentSuccessService.handlePaymentSuccess(orderNo, channelCode, channelOrderNo, paidFen);
            }
            return null;
        });
        return true;
    }

    @Override
    public ChannelOrderQueryVO queryAndSyncStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null) {
            throw new BizException("订单不存在，orderNo=" + orderNo);
        }
        String channelCode = resolveYunGouOsChannel(order, null);
        String beforeStatus = order.getLegacyStatus();

        PaymentOrder target = findQueryTargetPaymentOrder(orderNo, channelCode);
        ChannelOrderQueryVO vo = new ChannelOrderQueryVO();
        vo.setOrderNo(orderNo);
        vo.setChannelCode(channelCode);
        vo.setLocalOrderStatusBefore(beforeStatus);

        if (target == null) {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("尚未发起支付");
            vo.setLocalOrderStatusAfter(beforeStatus);
            vo.setLocalPayStatusAfter(order.getPayStatus());
            vo.setSynced(false);
            return vo;
        }

        PaymentAppConfig payConfig = resolveAppConfig(order, channelCode);
        YunGouOsChannelGateway.OrderQueryResult result = yunGouOsChannelGateway.queryOrder(payConfig, target.getPaymentNo());

        boolean synced = false;
        if (result.paid()) {
            Integer paidFen = StringUtils.hasText(result.moneyYuan())
                ? YunGouOsAmountPolicy.yuanToFen(result.moneyYuan())
                : target.getRequestAmount();
            String channelOrderNo = StringUtils.hasText(result.payNo()) ? result.payNo() : result.orderNo();
            synced = Boolean.TRUE.equals(distributedLockTemplate.execute("payment:order:" + orderNo, 3000L,
                () -> paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen)));
            vo.setChannelTradeState("SUCCESS");
            vo.setChannelTradeStateDesc("支付成功");
        } else {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("未支付");
        }

        OrderInfo after = orderPaymentApi.getOrderByOrderNo(orderNo);
        vo.setLocalOrderStatusAfter(after == null ? beforeStatus : after.getLegacyStatus());
        vo.setLocalPayStatusAfter(after == null ? order.getPayStatus() : after.getPayStatus());
        vo.setSynced(synced || !Objects.equals(beforeStatus, vo.getLocalOrderStatusAfter()));
        vo.setChannelRawBody(result.rawBody());
        return vo;
    }

    @Override
    public void checkOrderStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null || !OrderStatus.NOTPAY.getType().equals(order.getLegacyStatus())) {
            return;
        }
        String channelCode = resolveYunGouOsChannel(order, null);
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, channelCode);
        if (active == null) {
            orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
            return;
        }

        PaymentAppConfig payConfig = resolveAppConfig(order, channelCode);
        YunGouOsChannelGateway.OrderQueryResult result = yunGouOsChannelGateway.queryOrder(payConfig, active.getPaymentNo());
        if (result.paid()) {
            Integer paidFen = StringUtils.hasText(result.moneyYuan())
                ? YunGouOsAmountPolicy.yuanToFen(result.moneyYuan())
                : active.getRequestAmount();
            String channelOrderNo = StringUtils.hasText(result.payNo()) ? result.payNo() : result.orderNo();
            distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
                paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen);
                return null;
            });
            return;
        }

        try {
            yunGouOsChannelGateway.closeOrder(payConfig, channelCode, active.getPaymentNo());
        } catch (RuntimeException e) {
            log.warn("YunGouOS 渠道关单异常（继续推进本地超时关单），orderNo={}, paymentNo={}, err={}",
                orderNo, active.getPaymentNo(), e.getMessage());
        }
        orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
    }

    @Override
    public ChannelRefundResult executeRefund(ChannelRefundCommand command) {
        String channelCode = normalizeChannelCode(command.getChannel());
        PaymentOrder paymentOrder = resolvePaymentOrderForRefund(command.getOrderNo(), command.getPaymentNo(), channelCode);
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(command.getOrderNo());
        PaymentAppConfig payConfig = resolveAppConfig(order, channelCode);

        String refundYuan = YunGouOsAmountPolicy.fenToYuan(command.getRefundAmount());
        String notifyUrl = buildNotifyUrl(payConfig, NOTIFY_PATH_REFUND);
        try {
            YunGouOsChannelGateway.RefundSubmitResult submitResult = yunGouOsChannelGateway.refundOrder(
                payConfig,
                channelCode,
                paymentOrder.getPaymentNo(),
                command.getRefundNo(),
                refundYuan,
                command.getReason(),
                notifyUrl
            );
            return ChannelRefundResult.processing(submitResult.rawBody());
        } catch (BizException e) {
            return ChannelRefundResult.failed(null, e.getMessage());
        }
    }

    @Override
    public ChannelRefundStatus queryRefund(ChannelRefundQuery query) {
        String channelCode = normalizeChannelCode(query.getChannel());
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(query.getOrderNo());
        PaymentAppConfig payConfig = resolveAppConfig(order, channelCode);

        YunGouOsChannelGateway.RefundQueryResult result = yunGouOsChannelGateway.queryRefund(
            payConfig, channelCode, query.getRefundNo());
        ChannelRefundStatus status = new ChannelRefundStatus();
        status.setChannelStatus(result.refundStatus());
        status.setState(mapRefundState(result.refundStatus()));
        status.setRawBody(result.rawBody());
        status.setChannelRefundId(result.channelRefundNo());
        if (StringUtils.hasText(result.refundMoneyYuan())) {
            status.setRefundAmount(YunGouOsAmountPolicy.yuanToFen(result.refundMoneyYuan()));
        }
        return status;
    }

    @Override
    public ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query) {
        ChannelRefundStatus status = queryRefund(query);
        return ChannelRefundSyncResult.of(
            query.getOrderNo(),
            query.getRefundNo(),
            status.getChannelRefundId(),
            status.getChannelStatus(),
            status.getState(),
            status.getRawBody(),
            status.getTotalFee(),
            status.getRefundAmount()
        );
    }

    @Override
    public ChannelRefundSyncResult processRefundNotify(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            throw new BizException("YunGouOS 退款回调参数为空");
        }
        String outTradeNo = params.get("outTradeNo");
        String outTradeRefundNo = params.get("outTradeRefundNo");
        String refundNo = StringUtils.hasText(outTradeRefundNo) ? outTradeRefundNo : params.get("refundNo");
        String mchId = params.get("mchId");
        String sign = params.get("sign");

        if (!StringUtils.hasText(outTradeNo) || !StringUtils.hasText(refundNo) || !StringUtils.hasText(mchId)) {
            throw new BizException("YunGouOS 退款回调缺少必要字段");
        }
        PaymentOrder paymentOrder = paymentOrderRepository.findByPaymentNo(outTradeNo);
        if (paymentOrder == null) {
            throw new BizException("YunGouOS 退款回调未找到对应支付单：" + outTradeNo);
        }
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(paymentOrder.getOrderNo());
        PaymentAppConfig payConfig = resolveAppConfig(order, paymentOrder.getChannel());

        if (!Objects.equals(mchId.trim(), payConfig.getYungouosMchId())) {
            throw new BizException("YunGouOS 退款回调商户号不匹配");
        }
        if (!YunGouOsSignPolicy.verify(params, sign, payConfig.getYungouosKey())) {
            throw new BizException("YunGouOS 退款回调验签失败");
        }

        String code = params.get("code");
        ChannelRefundState state = "1".equals(code) ? ChannelRefundState.SUCCESS : ChannelRefundState.ABNORMAL;
        Integer refundAmount = StringUtils.hasText(params.get("refundMoney"))
            ? YunGouOsAmountPolicy.yuanToFen(params.get("refundMoney"))
            : null;
        return ChannelRefundSyncResult.of(
            paymentOrder.getOrderNo(),
            refundNo,
            params.get("refundNo"),
            code,
            state,
            params.toString(),
            paymentOrder.getRequestAmount(),
            refundAmount
        );
    }

    private PaymentOrder findQueryTargetPaymentOrder(String orderNo, String channelCode) {
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, channelCode);
        if (active != null) {
            return active;
        }
        return paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(orderNo, channelCode);
    }

    private PaymentOrder resolvePaymentOrderForRefund(String orderNo, String paymentNo, String channelCode) {
        if (StringUtils.hasText(paymentNo)) {
            PaymentOrder byNo = paymentOrderRepository.findByPaymentNo(paymentNo);
            if (byNo != null) {
                return byNo;
            }
        }
        PaymentOrder latest = paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(orderNo, channelCode);
        if (latest == null) {
            throw new BizException("未找到对应的 YunGouOS 成功支付单，orderNo=" + orderNo);
        }
        return latest;
    }

    private PaymentAppConfig resolveAppConfig(OrderInfo order, String channelCode) {
        if (order != null && order.getPaymentAppId() != null) {
            PaymentAppConfig byId = paymentConfigGateway.getAppConfig(order.getPaymentAppId());
            if (byId != null && channelCode.equals(byId.getChannelCode())) {
                return byId;
            }
        }
        return paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(channelCode);
    }

    private String resolveYunGouOsChannel(OrderInfo order, String requestedChannelCode) {
        if (StringUtils.hasText(requestedChannelCode)) {
            String normalized = normalizeChannelCode(requestedChannelCode);
            if (PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY.equals(normalized)
                || PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(normalized)) {
                return normalized;
            }
            throw new BizException("不支持的 YunGouOS 渠道编码：" + requestedChannelCode);
        }
        String payType = order.getPaymentType();
        if (PayType.YUNGOUOS_WXPAY.getType().equals(payType)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY.equals(payType)) {
            return PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY;
        }
        if (PayType.YUNGOUOS_ALIPAY.getType().equals(payType)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(payType)) {
            return PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY;
        }
        throw new BizException("订单支付方式不是 YunGouOS 渠道：" + payType);
    }

    private String normalizeChannelCode(String channel) {
        if (PayType.YUNGOUOS_WXPAY.getType().equals(channel)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY.equals(channel)) {
            return PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY;
        }
        if (PayType.YUNGOUOS_ALIPAY.getType().equals(channel)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(channel)) {
            return PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY;
        }
        throw new BizException("不支持的 YunGouOS 渠道：" + channel);
    }

    private ChannelRefundState mapRefundState(String rawStatus) {
        if ("1".equals(rawStatus) || "SUCCESS".equalsIgnoreCase(rawStatus)) {
            return ChannelRefundState.SUCCESS;
        }
        if ("0".equals(rawStatus) || "PROCESSING".equalsIgnoreCase(rawStatus)) {
            return ChannelRefundState.PROCESSING;
        }
        if ("2".equals(rawStatus) || "FAIL".equalsIgnoreCase(rawStatus) || "FAILED".equalsIgnoreCase(rawStatus)) {
            return ChannelRefundState.ABNORMAL;
        }
        return ChannelRefundState.UNKNOWN;
    }

    private String buildNotifyUrl(PaymentAppConfig payConfig, String suffixPath) {
        String base = payConfig == null ? null : payConfig.getNotifyUrl();
        if (!StringUtils.hasText(base)) {
            return null;
        }
        String trimmed = base.trim();
        if (trimmed.endsWith(suffixPath)) {
            return trimmed;
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) + suffixPath : trimmed + suffixPath;
    }

    private YunGouOsPayVO buildPayVO(String orderNo, PaymentOrder paymentOrder, String channelCode, String codeUrl) {
        YunGouOsPayVO vo = new YunGouOsPayVO();
        vo.setOrderNo(orderNo);
        vo.setPaymentNo(paymentOrder.getPaymentNo());
        vo.setChannelCode(channelCode);
        vo.setCodeUrl(codeUrl);
        vo.setExpireTime(paymentOrder.getExpireTime());
        return vo;
    }
}
