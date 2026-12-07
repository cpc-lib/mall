package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.PayPalPayService;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.dto.ChannelOrderQueryVO;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.PayPalPayVO;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalOrderResult;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalRefundResult;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.policy.PayPalAmountPolicy;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLock;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;

/**
 * PayPal REST API v2 应用服务实现：复用本地 1:N PaymentOrder、t_payment_deal 双唯一与 Outbox 事件体系。
 */
@Service
@Slf4j
public class PayPalPayServiceImpl implements PayPalPayService {

    private static final String DEFAULT_CURRENCY = "USD";
    private static final String DEFAULT_RETURN_URL = "http://localhost:3000/#/orders?paypal_paid=1&orderNo={ORDER_NO}";
    private static final String DEFAULT_CANCEL_URL = "http://localhost:3000/#/orders?paypal_cancel=1&orderNo={ORDER_NO}";

    private final OrderPaymentApi orderPaymentApi;
    private final OrderStatusCommandApi orderStatusCommandApi;
    private final PaymentOrderService paymentOrderService;
    private final PaymentOrderRepository paymentOrderRepository;
    private final PaymentConfigGateway paymentConfigGateway;
    private final PaymentSuccessService paymentSuccessService;
    private final PayPalChannelGateway payPalChannelGateway;
    private final DistributedLockTemplate distributedLockTemplate;
    private final ObjectMapper objectMapper;
    private final ChannelRefundNotifyRelayService refundNotifyRelayService;

    public PayPalPayServiceImpl(OrderPaymentApi orderPaymentApi,
                                OrderStatusCommandApi orderStatusCommandApi,
                                PaymentOrderService paymentOrderService,
                                PaymentOrderRepository paymentOrderRepository,
                                PaymentConfigGateway paymentConfigGateway,
                                PaymentSuccessService paymentSuccessService,
                                PayPalChannelGateway payPalChannelGateway,
                                DistributedLockTemplate distributedLockTemplate,
                                ObjectMapper objectMapper,
                                ChannelRefundNotifyRelayService refundNotifyRelayService) {
        this.orderPaymentApi = orderPaymentApi;
        this.orderStatusCommandApi = orderStatusCommandApi;
        this.paymentOrderService = paymentOrderService;
        this.paymentOrderRepository = paymentOrderRepository;
        this.paymentConfigGateway = paymentConfigGateway;
        this.paymentSuccessService = paymentSuccessService;
        this.payPalChannelGateway = payPalChannelGateway;
        this.distributedLockTemplate = distributedLockTemplate;
        this.objectMapper = objectMapper;
        this.refundNotifyRelayService = refundNotifyRelayService;
    }

    @Override
    @DistributedLock(key = "'payment:order:' + #orderNo", waitTimeMillis = 3000L)
    public PayPalPayVO createOrderByOrderNo(String orderNo) {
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

        PaymentAppConfig payConfig = resolvePayPalAppConfig(order);
        if (payConfig.isDeprecated()) {
            throw new BizException("PayPal 支付渠道已废弃，禁止发起新支付");
        }

        PaymentOrder paymentOrder = paymentOrderService.startPayment(order, PaymentConfigGateway.CHANNEL_PAYPAL);
        if (StringUtils.hasText(paymentOrder.getCodeUrl())) {
            String existingId = PayPalAmountPolicy.extractOrderIdFromApproveUrl(paymentOrder.getCodeUrl());
            return buildPayVO(order.getOrderNo(), paymentOrder, existingId, paymentOrder.getCodeUrl());
        }

        String amountValue = PayPalAmountPolicy.minorToDecimal(order.getTotalFee());
        String currency = resolveCurrency(payConfig);
        String desc = StringUtils.hasText(order.getTitle()) ? order.getTitle() : ("Order " + order.getOrderNo());
        String returnUrl = resolveRedirectUrl(payConfig.getPaypalReturnUrl(), DEFAULT_RETURN_URL, order.getOrderNo());
        String cancelUrl = resolveRedirectUrl(payConfig.getPaypalCancelUrl(), DEFAULT_CANCEL_URL, order.getOrderNo());

        PayPalOrderResult created = payPalChannelGateway.createOrder(
            payConfig, paymentOrder.getPaymentNo(), order.getOrderNo(),
            amountValue, currency, desc, returnUrl, cancelUrl
        );
        if (created == null || !StringUtils.hasText(created.approveUrl())) {
            throw new BizException("PayPal 未返回支付审批链接");
        }

        paymentOrderService.markPaying(paymentOrder.getPaymentNo(), created.approveUrl());
        orderPaymentApi.saveCodeUrl(order.getOrderNo(), created.approveUrl());
        return buildPayVO(order.getOrderNo(), paymentOrder, created.paypalOrderId(), created.approveUrl());
    }

    @Override
    public boolean processWebhook(Map<String, String> headers, String rawPayload) {
        if (!StringUtils.hasText(rawPayload)) {
            return false;
        }
        PaymentAppConfig payConfig = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        if (payConfig == null || !payPalChannelGateway.verifyWebhookSignature(payConfig, headers, rawPayload)) {
            log.warn("PayPal Webhook 验签失败");
            return false;
        }
        try {
            JsonNode event = objectMapper.readTree(rawPayload);
            String eventType = event.path("event_type").asText("");
            JsonNode resource = event.path("resource");

            if ("CHECKOUT.ORDER.APPROVED".equalsIgnoreCase(eventType)) {
                String paypalOrderId = resource.path("id").asText("");
                if (StringUtils.hasText(paypalOrderId)) {
                    PayPalOrderResult captured = payPalChannelGateway.captureOrder(payConfig, paypalOrderId);
                    if (captured != null && "COMPLETED".equalsIgnoreCase(captured.status())) {
                        settleCapturedOrder(captured);
                    }
                }
                return true;
            }
            if ("PAYMENT.CAPTURE.COMPLETED".equalsIgnoreCase(eventType)) {
                String captureId = resource.path("id").asText("");
                String orderNo = resource.path("custom_id").asText("");
                String amountVal = resource.path("amount").path("value").asText("");
                if (StringUtils.hasText(orderNo) && StringUtils.hasText(amountVal)) {
                    int paidFen = PayPalAmountPolicy.decimalToMinor(amountVal);
                    OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
                    if (order != null && Objects.equals(order.getTotalFee(), paidFen)) {
                        distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
                            paymentSuccessService.handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, captureId, paidFen);
                            return null;
                        });
                    }
                }
                return true;
            }
            if ("PAYMENT.CAPTURE.REFUNDED".equalsIgnoreCase(eventType)
                || "PAYMENT.CAPTURE.REVERSED".equalsIgnoreCase(eventType)) {
                ChannelRefundSyncResult refundResult = handleRefundEvent(event, rawPayload);
                if (refundResult != null) {
                    refundNotifyRelayService.relay(PaymentConfigGateway.CHANNEL_PAYPAL, event.path("id").asText(null), refundResult);
                }
                return true;
            }
            log.debug("忽略非关注 PayPal Webhook 事件，eventType={}", eventType);
            return true;
        } catch (Exception e) {
            log.error("处理 PayPal Webhook 失败", e);
            return false;
        }
    }

    @Override
    public ChannelRefundSyncResult processRefundWebhook(Map<String, String> headers, String rawPayload) {
        if (!StringUtils.hasText(rawPayload)) {
            throw new BizException("PayPal Webhook 缺少 payload");
        }
        PaymentAppConfig payConfig = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        if (payConfig == null || !payPalChannelGateway.verifyWebhookSignature(payConfig, headers, rawPayload)) {
            throw new BizException("PayPal Webhook 验签失败");
        }
        try {
            JsonNode event = objectMapper.readTree(rawPayload);
            String eventType = event.path("event_type").asText("");
            if ("PAYMENT.CAPTURE.REFUNDED".equalsIgnoreCase(eventType)
                || "PAYMENT.CAPTURE.REVERSED".equalsIgnoreCase(eventType)) {
                ChannelRefundSyncResult result = handleRefundEvent(event, rawPayload);
                if (result != null) {
                    refundNotifyRelayService.relay(PaymentConfigGateway.CHANNEL_PAYPAL, event.path("id").asText(null), result);
                }
                return result;
            }
            log.debug("忽略非退款 PayPal Webhook 事件，eventType={}", eventType);
            return null;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("解析 PayPal 退款 Webhook 失败", e);
            throw new BizException("解析 PayPal 退款 Webhook 失败：" + e.getMessage());
        }
    }

    @Override
    public ChannelOrderQueryVO queryAndSyncStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null) {
            throw new BizException("订单不存在，orderNo=" + orderNo);
        }
        String beforeStatus = order.getLegacyStatus();

        ChannelOrderQueryVO vo = new ChannelOrderQueryVO();
        vo.setOrderNo(orderNo);
        vo.setChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        vo.setLocalOrderStatusBefore(beforeStatus);

        PaymentOrder target = findQueryTargetPaymentOrder(orderNo);
        if (target == null) {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("尚未发起 PayPal 支付");
            vo.setLocalOrderStatusAfter(beforeStatus);
            vo.setLocalPayStatusAfter(order.getPayStatus());
            vo.setSynced(false);
            return vo;
        }

        String paypalOrderId = PayPalAmountPolicy.extractOrderIdFromApproveUrl(target.getCodeUrl());
        if (!StringUtils.hasText(paypalOrderId)) {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("未找到 PayPal 订单号");
            vo.setLocalOrderStatusAfter(beforeStatus);
            vo.setLocalPayStatusAfter(order.getPayStatus());
            vo.setSynced(false);
            return vo;
        }

        PaymentAppConfig payConfig = resolvePayPalAppConfig(order);
        PayPalOrderResult result = payPalChannelGateway.getOrder(payConfig, paypalOrderId);
        if (result != null && "APPROVED".equalsIgnoreCase(result.status())) {
            result = payPalChannelGateway.captureOrder(payConfig, paypalOrderId);
        }

        boolean synced = false;
        if (result != null && "COMPLETED".equalsIgnoreCase(result.status())) {
            int paidFen = StringUtils.hasText(result.captureAmountValue())
                ? PayPalAmountPolicy.decimalToMinor(result.captureAmountValue())
                : (target.getRequestAmount() != null ? target.getRequestAmount() : order.getTotalFee());
            String channelOrderNo = StringUtils.hasText(result.captureId()) ? result.captureId() : result.paypalOrderId();
            synced = Boolean.TRUE.equals(distributedLockTemplate.execute("payment:order:" + orderNo, 3000L,
                () -> paymentSuccessService.handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, channelOrderNo, paidFen)));
            vo.setChannelTradeState("SUCCESS");
            vo.setChannelTradeStateDesc("支付成功");
        } else if (result != null && "VOIDED".equalsIgnoreCase(result.status())) {
            vo.setChannelTradeState("CLOSED");
            vo.setChannelTradeStateDesc("PayPal 订单已作废");
        } else {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("待支付（" + (result == null ? "CREATED" : result.status()) + "）");
        }

        OrderInfo after = orderPaymentApi.getOrderByOrderNo(orderNo);
        vo.setLocalOrderStatusAfter(after == null ? beforeStatus : after.getLegacyStatus());
        vo.setLocalPayStatusAfter(after == null ? order.getPayStatus() : after.getPayStatus());
        vo.setSynced(synced || !Objects.equals(beforeStatus, vo.getLocalOrderStatusAfter()));
        if (result != null) {
            vo.setChannelRawBody(result.rawBody());
        }
        return vo;
    }

    @Override
    public void checkOrderStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null || !OrderStatus.NOTPAY.getType().equals(order.getLegacyStatus())) {
            return;
        }
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, PaymentConfigGateway.CHANNEL_PAYPAL);
        if (active != null) {
            String paypalOrderId = PayPalAmountPolicy.extractOrderIdFromApproveUrl(active.getCodeUrl());
            if (StringUtils.hasText(paypalOrderId)) {
                PaymentAppConfig payConfig = resolvePayPalAppConfig(order);
                PayPalOrderResult result = payPalChannelGateway.getOrder(payConfig, paypalOrderId);
                if (result != null && "APPROVED".equalsIgnoreCase(result.status())) {
                    result = payPalChannelGateway.captureOrder(payConfig, paypalOrderId);
                }
                if (result != null && "COMPLETED".equalsIgnoreCase(result.status())) {
                    int paidFen = StringUtils.hasText(result.captureAmountValue())
                        ? PayPalAmountPolicy.decimalToMinor(result.captureAmountValue())
                        : (active.getRequestAmount() != null ? active.getRequestAmount() : order.getTotalFee());
                    String channelOrderNo = StringUtils.hasText(result.captureId()) ? result.captureId() : result.paypalOrderId();
                    distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
                        paymentSuccessService.handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, channelOrderNo, paidFen);
                        return null;
                    });
                    return;
                }
            }
        }
        orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
    }

    @Override
    public ChannelRefundResult executeRefund(ChannelRefundCommand command) {
        if (command == null || !StringUtils.hasText(command.getRefundNo())) {
            throw new BizException("退款单号不能为空");
        }
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(command.getOrderNo());
        PaymentAppConfig payConfig = resolvePayPalAppConfig(order);
        PaymentOrder po = StringUtils.hasText(command.getPaymentNo())
            ? paymentOrderRepository.findByPaymentNo(command.getPaymentNo())
            : paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(command.getOrderNo(), PaymentConfigGateway.CHANNEL_PAYPAL);
        if (po == null || !StringUtils.hasText(po.getChannelOrderNo())) {
            return ChannelRefundResult.failed(null, "未找到对应的 PayPal Capture ID，无法发起退款");
        }

        try {
            String amountValue = PayPalAmountPolicy.minorToDecimal(command.getRefundAmount());
            PayPalRefundResult res = payPalChannelGateway.refundCapture(
                payConfig, po.getChannelOrderNo(), command.getRefundNo(),
                amountValue, resolveCurrency(payConfig), command.getReason()
            );
            ChannelRefundState state = mapRefundState(res.status());
            if (state == ChannelRefundState.SUCCESS) {
                return ChannelRefundResult.success(res.refundId(), res.rawBody());
            }
            if (state == ChannelRefundState.ABNORMAL) {
                return ChannelRefundResult.failed(res.rawBody(), "PayPal 退款状态异常：" + res.status());
            }
            return ChannelRefundResult.processing(res.rawBody());
        } catch (BizException e) {
            return ChannelRefundResult.failed(null, e.getMessage());
        }
    }

    @Override
    public ChannelRefundStatus queryRefund(ChannelRefundQuery query) {
        if (query == null || !StringUtils.hasText(query.getRefundNo())) {
            throw new BizException("PayPal 退款查询缺少退款单号");
        }
        OrderInfo order = StringUtils.hasText(query.getOrderNo())
            ? orderPaymentApi.getOrderByOrderNo(query.getOrderNo())
            : null;
        PaymentAppConfig payConfig = resolvePayPalAppConfig(order);
        PayPalRefundResult res = payPalChannelGateway.getRefund(payConfig, query.getRefundNo());
        ChannelRefundStatus status = new ChannelRefundStatus();
        if (res != null) {
            status.setChannelRefundId(res.refundId());
            status.setChannelStatus(res.status());
            status.setState(mapRefundState(res.status()));
            status.setRawBody(res.rawBody());
            if (StringUtils.hasText(res.amountValue())) {
                status.setRefundAmount(PayPalAmountPolicy.decimalToMinor(res.amountValue()));
            }
        } else {
            status.setState(ChannelRefundState.PROCESSING);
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

    /**
     * 退款事件（PAYMENT.CAPTURE.REFUNDED / PAYMENT.CAPTURE.REVERSED）：resource 为 PayPal Refund 对象，
     * invoice_id 为本地退款单号；解析后写 Outbox，以 REFUND_CHANNEL_NOTIFIED 事件通知退款服务。
     */
    private ChannelRefundSyncResult handleRefundEvent(JsonNode event, String rawPayload) {
        JsonNode resource = event.path("resource");
        String refundNo = resource.path("invoice_id").asText("");
        if (!StringUtils.hasText(refundNo)) {
            refundNo = resource.path("custom_id").asText("");
        }
        if (!StringUtils.hasText(refundNo)) {
            log.warn("PayPal 退款事件缺少 invoice_id / custom_id，忽略，channelRefundId={}", resource.path("id").asText(""));
            return null;
        }
        String status = resource.path("status").asText("COMPLETED");
        String amountVal = resource.path("amount").path("value").asText("");
        Integer refundAmount = StringUtils.hasText(amountVal) ? PayPalAmountPolicy.decimalToMinor(amountVal) : null;
        return ChannelRefundSyncResult.of(
            null,
            refundNo,
            resource.path("id").asText(""),
            status,
            mapRefundState(status),
            rawPayload,
            null,
            refundAmount
        );
    }

    private void settleCapturedOrder(PayPalOrderResult captured) {
        if (!StringUtils.hasText(captured.referenceId())) {
            return;
        }
        PaymentOrder po = paymentOrderRepository.findByPaymentNo(captured.referenceId());
        if (po == null) {
            return;
        }
        int paidFen = StringUtils.hasText(captured.captureAmountValue())
            ? PayPalAmountPolicy.decimalToMinor(captured.captureAmountValue())
            : (po.getRequestAmount() == null ? 0 : po.getRequestAmount());
        if (po.getRequestAmount() != null && paidFen != po.getRequestAmount()) {
            log.warn("PayPal Capture 金额不匹配，paymentNo={}, expected={}, actual={}",
                po.getPaymentNo(), po.getRequestAmount(), paidFen);
            return;
        }
        String channelOrderNo = StringUtils.hasText(captured.captureId()) ? captured.captureId() : captured.paypalOrderId();
        String orderNo = po.getOrderNo();
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
            if (order != null) {
                paymentSuccessService.handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, channelOrderNo, paidFen);
            } else {
                paymentSuccessService.handlePaymentSuccess(orderNo, PaymentConfigGateway.CHANNEL_PAYPAL, channelOrderNo, paidFen);
            }
            return null;
        });
    }

    private PaymentOrder findQueryTargetPaymentOrder(String orderNo) {
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, PaymentConfigGateway.CHANNEL_PAYPAL);
        return active != null ? active : paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(orderNo, PaymentConfigGateway.CHANNEL_PAYPAL);
    }

    private PaymentAppConfig resolvePayPalAppConfig(OrderInfo order) {
        if (order != null && order.getPaymentAppId() != null) {
            PaymentAppConfig cfg = paymentConfigGateway.getAppConfig(order.getPaymentAppId());
            if (cfg != null && PaymentConfigGateway.CHANNEL_PAYPAL.equals(cfg.getChannelCode())) {
                return cfg;
            }
        }
        return paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
    }

    private String resolveCurrency(PaymentAppConfig cfg) {
        return (cfg != null && StringUtils.hasText(cfg.getPaypalCurrency()))
            ? cfg.getPaypalCurrency().trim().toUpperCase()
            : DEFAULT_CURRENCY;
    }

    private String resolveRedirectUrl(String template, String fallback, String orderNo) {
        String base = StringUtils.hasText(template) ? template.trim() : fallback;
        return base.replace("{ORDER_NO}", orderNo);
    }

    private ChannelRefundState mapRefundState(String paypalStatus) {
        if ("COMPLETED".equalsIgnoreCase(paypalStatus)) {
            return ChannelRefundState.SUCCESS;
        }
        if ("FAILED".equalsIgnoreCase(paypalStatus) || "CANCELLED".equalsIgnoreCase(paypalStatus)) {
            return ChannelRefundState.ABNORMAL;
        }
        return ChannelRefundState.PROCESSING;
    }

    private PayPalPayVO buildPayVO(String orderNo, PaymentOrder po, String paypalOrderId, String approveUrl) {
        PayPalPayVO vo = new PayPalPayVO();
        vo.setOrderNo(orderNo);
        vo.setPaymentNo(po.getPaymentNo());
        vo.setChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        vo.setPaypalOrderId(paypalOrderId);
        vo.setApproveUrl(approveUrl);
        vo.setExpireTime(po.getExpireTime());
        return vo;
    }
}
