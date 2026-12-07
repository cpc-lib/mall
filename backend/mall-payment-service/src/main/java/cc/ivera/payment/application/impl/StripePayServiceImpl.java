package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.StripePayService;
import cc.ivera.payment.application.dto.ChannelOrderQueryVO;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.StripePayVO;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeRefundResult;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeSessionResult;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.policy.StripeSignPolicy;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLock;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.Objects;

/**
 * Stripe 支付应用服务实现：复用本地 1:N PaymentOrder、t_payment_deal 双唯一与 Outbox 事件体系。
 */
@Service
@Slf4j
public class StripePayServiceImpl implements StripePayService {

    private static final String DEFAULT_SUCCESS_URL = "http://localhost:3000/#/orders?stripe_paid=1&orderNo={ORDER_NO}";
    private static final String DEFAULT_CANCEL_URL = "http://localhost:3000/#/orders?stripe_cancel=1&orderNo={ORDER_NO}";

    private final OrderPaymentApi orderPaymentApi;
    private final OrderStatusCommandApi orderStatusCommandApi;
    private final PaymentOrderService paymentOrderService;
    private final PaymentOrderRepository paymentOrderRepository;
    private final PaymentConfigGateway paymentConfigGateway;
    private final PaymentSuccessService paymentSuccessService;
    private final StripeChannelGateway stripeChannelGateway;
    private final DistributedLockTemplate distributedLockTemplate;
    private final ObjectMapper objectMapper;
    private final ChannelRefundNotifyRelayService refundNotifyRelayService;

    public StripePayServiceImpl(OrderPaymentApi orderPaymentApi,
                                OrderStatusCommandApi orderStatusCommandApi,
                                PaymentOrderService paymentOrderService,
                                PaymentOrderRepository paymentOrderRepository,
                                PaymentConfigGateway paymentConfigGateway,
                                PaymentSuccessService paymentSuccessService,
                                StripeChannelGateway stripeChannelGateway,
                                DistributedLockTemplate distributedLockTemplate,
                                ObjectMapper objectMapper,
                                ChannelRefundNotifyRelayService refundNotifyRelayService) {
        this.orderPaymentApi = orderPaymentApi;
        this.orderStatusCommandApi = orderStatusCommandApi;
        this.paymentOrderService = paymentOrderService;
        this.paymentOrderRepository = paymentOrderRepository;
        this.paymentConfigGateway = paymentConfigGateway;
        this.paymentSuccessService = paymentSuccessService;
        this.stripeChannelGateway = stripeChannelGateway;
        this.distributedLockTemplate = distributedLockTemplate;
        this.objectMapper = objectMapper;
        this.refundNotifyRelayService = refundNotifyRelayService;
    }

    @Override
    @DistributedLock(key = "'payment:order:' + #orderNo", waitTimeMillis = 3000L)
    public StripePayVO createCheckoutByOrderNo(String orderNo) {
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

        String channelCode = resolveStripeChannelCode(order);
        PaymentAppConfig payConfig = resolveStripeAppConfig(order, channelCode);
        if (payConfig.isDeprecated()) {
            throw new BizException("该支付渠道已废弃，禁止发起新支付");
        }

        PaymentOrder paymentOrder = paymentOrderService.startPayment(order, channelCode);
        if (StringUtils.hasText(paymentOrder.getCodeUrl())) {
            String existingSessionId = StripeSignPolicy.extractSessionIdFromUrl(paymentOrder.getCodeUrl());
            return buildPayVO(order.getOrderNo(), paymentOrder, channelCode, existingSessionId, paymentOrder.getCodeUrl(), payConfig);
        }

        String productName = StringUtils.hasText(order.getTitle()) ? order.getTitle() : ("订单 " + order.getOrderNo());
        String successUrl = resolveRedirectUrl(payConfig.getStripeSuccessUrl(), DEFAULT_SUCCESS_URL, order.getOrderNo());
        String cancelUrl = resolveRedirectUrl(payConfig.getStripeCancelUrl(), DEFAULT_CANCEL_URL, order.getOrderNo());

        StripeSessionResult session = stripeChannelGateway.createCheckoutSession(
            payConfig,
            paymentOrder.getPaymentNo(),
            order.getOrderNo(),
            order.getTotalFee(),
            productName,
            successUrl,
            cancelUrl
        );
        if (session == null || !StringUtils.hasText(session.checkoutUrl())) {
            throw new BizException("Stripe 未返回 Checkout 支付链接");
        }

        paymentOrderService.markPaying(paymentOrder.getPaymentNo(), session.checkoutUrl());
        orderPaymentApi.saveCodeUrl(order.getOrderNo(), session.checkoutUrl());
        return buildPayVO(order.getOrderNo(), paymentOrder, channelCode, session.sessionId(), session.checkoutUrl(), payConfig);
    }

    @Override
    public boolean processWebhook(String rawPayload, String sigHeader) {
        if (!StringUtils.hasText(rawPayload) || !StringUtils.hasText(sigHeader)) {
            log.warn("Stripe Webhook 缺少 payload 或 Stripe-Signature 请求头");
            return false;
        }
        PaymentAppConfig payConfig = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        if (payConfig == null || !StringUtils.hasText(payConfig.getStripeWebhookSecret())) {
            log.warn("Stripe 渠道未配置 Webhook Secret，拒绝处理回调");
            return false;
        }

        boolean verified = StripeSignPolicy.verifyWebhookSignature(
            rawPayload,
            sigHeader,
            payConfig.getStripeWebhookSecret().trim(),
            Instant.now().getEpochSecond(),
            StripeSignPolicy.DEFAULT_TOLERANCE_SECONDS
        );
        if (!verified) {
            log.warn("Stripe Webhook 验签失败");
            return false;
        }

        try {
            JsonNode event = objectMapper.readTree(rawPayload);
            String eventType = event.path("type").asText("");
            JsonNode obj = event.path("data").path("object");
            if ("checkout.session.completed".equals(eventType)
                || "checkout.session.async_payment_succeeded".equals(eventType)) {
                handleCheckoutSessionPaid(obj);
            } else if ("refund.created".equals(eventType)
                || "refund.updated".equals(eventType)
                || "charge.refund.updated".equals(eventType)) {
                ChannelRefundSyncResult refundResult = handleRefundEvent(event, rawPayload);
                if (refundResult != null) {
                    refundNotifyRelayService.relay(PaymentConfigGateway.CHANNEL_STRIPE, event.path("id").asText(null), refundResult);
                }
            } else {
                log.debug("忽略非关注 Stripe Webhook 事件，type={}", eventType);
            }
            return true;
        } catch (Exception e) {
            log.error("解析或处理 Stripe Webhook 失败", e);
            return false;
        }
    }

    @Override
    public ChannelRefundSyncResult processRefundWebhook(String rawPayload, String sigHeader) {
        if (!StringUtils.hasText(rawPayload) || !StringUtils.hasText(sigHeader)) {
            throw new BizException("Stripe Webhook 缺少 payload 或 Stripe-Signature 请求头");
        }
        PaymentAppConfig payConfig = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        if (payConfig == null || !StringUtils.hasText(payConfig.getStripeWebhookSecret())) {
            throw new BizException("Stripe 渠道未配置 Webhook Secret，拒绝处理回调");
        }
        boolean verified = StripeSignPolicy.verifyWebhookSignature(
            rawPayload,
            sigHeader,
            payConfig.getStripeWebhookSecret().trim(),
            Instant.now().getEpochSecond(),
            StripeSignPolicy.DEFAULT_TOLERANCE_SECONDS
        );
        if (!verified) {
            throw new BizException("Stripe Webhook 验签失败");
        }
        try {
            JsonNode event = objectMapper.readTree(rawPayload);
            String eventType = event.path("type").asText("");
            if ("refund.created".equals(eventType)
                || "refund.updated".equals(eventType)
                || "charge.refund.updated".equals(eventType)) {
                ChannelRefundSyncResult result = handleRefundEvent(event, rawPayload);
                if (result != null) {
                    refundNotifyRelayService.relay(PaymentConfigGateway.CHANNEL_STRIPE, event.path("id").asText(null), result);
                }
                return result;
            }
            log.debug("忽略非退款 Stripe Webhook 事件，type={}", eventType);
            return null;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("解析 Stripe 退款 Webhook 失败", e);
            throw new BizException("解析 Stripe 退款 Webhook 失败：" + e.getMessage());
        }
    }

    private void handleCheckoutSessionPaid(JsonNode sessionObj) {
        String paymentStatus = sessionObj.path("payment_status").asText("");
        if (!"paid".equalsIgnoreCase(paymentStatus)) {
            log.info("Stripe Checkout Session 尚未 paid，paymentStatus={}", paymentStatus);
            return;
        }
        String paymentNo = sessionObj.path("client_reference_id").asText("");
        if (!StringUtils.hasText(paymentNo)) {
            paymentNo = sessionObj.path("metadata").path("payment_no").asText("");
        }
        if (!StringUtils.hasText(paymentNo)) {
            log.warn("Stripe Checkout Session 缺少 client_reference_id / metadata.payment_no");
            return;
        }
        PaymentOrder paymentOrder = paymentOrderRepository.findByPaymentNo(paymentNo);
        if (paymentOrder == null) {
            log.warn("Stripe Webhook 未找到本地支付单，paymentNo={}", paymentNo);
            return;
        }
        long amountTotal = sessionObj.path("amount_total").asLong(-1L);
        if (amountTotal <= 0L || (paymentOrder.getRequestAmount() != null && amountTotal != paymentOrder.getRequestAmount().longValue())) {
            log.warn("Stripe Webhook 金额不匹配，paymentNo={}, expected={}, actual={}",
                paymentNo, paymentOrder.getRequestAmount(), amountTotal);
            return;
        }
        String paymentIntentId = sessionObj.path("payment_intent").asText("");
        String channelOrderNo = StringUtils.hasText(paymentIntentId)
            ? paymentIntentId
            : sessionObj.path("id").asText(paymentNo);

        String orderNo = paymentOrder.getOrderNo();
        String channelCode = StringUtils.hasText(paymentOrder.getChannel())
            ? paymentOrder.getChannel()
            : PaymentConfigGateway.CHANNEL_STRIPE;
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        int paidFen = (int) amountTotal;
        distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
            if (order != null) {
                paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen);
            } else {
                paymentSuccessService.handlePaymentSuccess(orderNo, channelCode, channelOrderNo, paidFen);
            }
            return null;
        });
    }

    @Override
    public ChannelOrderQueryVO queryAndSyncStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null) {
            throw new BizException("订单不存在，orderNo=" + orderNo);
        }
        String channelCode = resolveStripeChannelCode(order);
        String beforeStatus = order.getLegacyStatus();

        ChannelOrderQueryVO vo = new ChannelOrderQueryVO();
        vo.setOrderNo(orderNo);
        vo.setChannelCode(channelCode);
        vo.setLocalOrderStatusBefore(beforeStatus);

        PaymentOrder target = findQueryTargetPaymentOrder(orderNo, channelCode);
        if (target == null) {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("尚未发起支付");
            vo.setLocalOrderStatusAfter(beforeStatus);
            vo.setLocalPayStatusAfter(order.getPayStatus());
            vo.setSynced(false);
            return vo;
        }

        PaymentAppConfig payConfig = resolveStripeAppConfig(order, channelCode);
        StripeSessionResult session = queryStripeSession(payConfig, target);
        if (session == null) {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("未查询到 Stripe 会话");
            vo.setLocalOrderStatusAfter(beforeStatus);
            vo.setLocalPayStatusAfter(order.getPayStatus());
            vo.setSynced(false);
            return vo;
        }

        boolean synced = false;
        if ("paid".equalsIgnoreCase(session.paymentStatus())) {
            int paidFen = session.amountTotal() != null
                ? session.amountTotal().intValue()
                : (target.getRequestAmount() != null ? target.getRequestAmount() : order.getTotalFee());
            String channelOrderNo = StringUtils.hasText(session.paymentIntentId())
                ? session.paymentIntentId()
                : session.sessionId();
            synced = Boolean.TRUE.equals(distributedLockTemplate.execute("payment:order:" + orderNo, 3000L,
                () -> paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen)));
            vo.setChannelTradeState("SUCCESS");
            vo.setChannelTradeStateDesc("支付成功");
        } else if ("expired".equalsIgnoreCase(session.status())) {
            vo.setChannelTradeState("CLOSED");
            vo.setChannelTradeStateDesc("支付会话已过期");
        } else {
            vo.setChannelTradeState("NOTPAY");
            vo.setChannelTradeStateDesc("待支付（" + (session.status() == null ? "open" : session.status()) + "）");
        }

        OrderInfo after = orderPaymentApi.getOrderByOrderNo(orderNo);
        vo.setLocalOrderStatusAfter(after == null ? beforeStatus : after.getLegacyStatus());
        vo.setLocalPayStatusAfter(after == null ? order.getPayStatus() : after.getPayStatus());
        vo.setSynced(synced || !Objects.equals(beforeStatus, vo.getLocalOrderStatusAfter()));
        vo.setChannelRawBody(session.rawBody());
        return vo;
    }

    @Override
    public void checkOrderStatus(String orderNo) {
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(orderNo);
        if (order == null || !OrderStatus.NOTPAY.getType().equals(order.getLegacyStatus())) {
            return;
        }
        String channelCode = resolveStripeChannelCode(order);
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, channelCode);
        if (active == null) {
            orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
            return;
        }

        PaymentAppConfig payConfig = resolveStripeAppConfig(order, channelCode);
        StripeSessionResult session = queryStripeSession(payConfig, active);
        if (session != null && "paid".equalsIgnoreCase(session.paymentStatus())) {
            int paidFen = session.amountTotal() != null
                ? session.amountTotal().intValue()
                : (active.getRequestAmount() != null ? active.getRequestAmount() : order.getTotalFee());
            String channelOrderNo = StringUtils.hasText(session.paymentIntentId())
                ? session.paymentIntentId()
                : session.sessionId();
            distributedLockTemplate.execute("payment:order:" + orderNo, 3000L, () -> {
                paymentSuccessService.handlePaymentSuccess(order, channelCode, channelOrderNo, paidFen);
                return null;
            });
            return;
        }
        if (session != null && "open".equalsIgnoreCase(session.status())) {
            stripeChannelGateway.expireCheckoutSession(payConfig, session.sessionId());
        }
        orderStatusCommandApi.closeIfNotPay(orderNo, OrderStatus.CLOSED);
    }

    @Override
    public ChannelRefundResult executeRefund(ChannelRefundCommand command) {
        if (command == null || !StringUtils.hasText(command.getRefundNo())) {
            throw new BizException("退款单号不能为空");
        }
        OrderInfo order = orderPaymentApi.getOrderByOrderNo(command.getOrderNo());
        String channelCode = resolveStripeChannelCode(order);
        PaymentAppConfig payConfig = resolveStripeAppConfig(order, channelCode);
        String paymentIntentId = resolvePaymentIntentId(payConfig, command.getPaymentNo(), command.getOrderNo(), channelCode);
        if (!StringUtils.hasText(paymentIntentId)) {
            return ChannelRefundResult.failed(null, "未找到对应的 Stripe PaymentIntent，无法发起渠道退款");
        }

        try {
            StripeRefundResult result = stripeChannelGateway.createRefund(
                payConfig,
                paymentIntentId,
                command.getRefundNo(),
                command.getRefundAmount(),
                command.getReason()
            );
            ChannelRefundState state = mapRefundState(result.status());
            if (state == ChannelRefundState.SUCCESS) {
                return ChannelRefundResult.success(result.refundId(), result.rawBody());
            }
            if (state == ChannelRefundState.ABNORMAL) {
                return ChannelRefundResult.failed(result.rawBody(), result.failureReason());
            }
            return ChannelRefundResult.processing(result.rawBody());
        } catch (BizException e) {
            return ChannelRefundResult.failed(null, e.getMessage());
        }
    }

    @Override
    public ChannelRefundStatus queryRefund(ChannelRefundQuery query) {
        if (query == null || !StringUtils.hasText(query.getRefundNo())) {
            throw new BizException("Stripe 退款查询缺少退款单号");
        }
        OrderInfo order = StringUtils.hasText(query.getOrderNo())
            ? orderPaymentApi.getOrderByOrderNo(query.getOrderNo())
            : null;
        String channelCode = resolveStripeChannelCode(order);
        PaymentAppConfig payConfig = resolveStripeAppConfig(order, channelCode);
        String paymentIntentId = resolvePaymentIntentId(payConfig, null, query.getOrderNo(), channelCode);
        if (!StringUtils.hasText(paymentIntentId)) {
            throw new BizException("未找到订单对应的 Stripe PaymentIntent，orderNo=" + query.getOrderNo());
        }

        StripeRefundResult result = stripeChannelGateway.findRefundByPaymentIntentAndRefundNo(
            payConfig, paymentIntentId, query.getRefundNo());
        ChannelRefundStatus status = new ChannelRefundStatus();
        if (result == null) {
            status.setChannelStatus("NOT_FOUND");
            status.setState(ChannelRefundState.PROCESSING);
            return status;
        }
        status.setChannelRefundId(result.refundId());
        status.setChannelStatus(result.status());
        status.setState(mapRefundState(result.status()));
        status.setRawBody(result.rawBody());
        if (result.amount() != null) {
            status.setRefundAmount(result.amount().intValue());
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
     * 退款事件（refund.created / refund.updated / charge.refund.updated）：解析后写 Outbox，
     * 以 REFUND_CHANNEL_NOTIFIED 事件通知退款服务；支付服务自身不写 t_refund_*。
     */
    private ChannelRefundSyncResult handleRefundEvent(JsonNode event, String rawPayload) {
        JsonNode refundObj = event.path("data").path("object");
        String refundNo = refundObj.path("metadata").path("refund_no").asText("");
        if (!StringUtils.hasText(refundNo)) {
            log.warn("Stripe 退款事件缺少 metadata.refund_no，忽略，channelRefundId={}", refundObj.path("id").asText(""));
            return null;
        }
        String orderNo = refundObj.path("metadata").path("order_no").asText(null);
        String status = refundObj.path("status").asText("");
        Integer refundAmount = refundObj.path("amount").isNumber() ? refundObj.path("amount").asInt() : null;
        return ChannelRefundSyncResult.of(
            orderNo,
            refundNo,
            refundObj.path("id").asText(""),
            status,
            mapRefundState(status),
            rawPayload,
            null,
            refundAmount
        );
    }

    private StripeSessionResult queryStripeSession(PaymentAppConfig payConfig, PaymentOrder target) {
        String sessionId = StripeSignPolicy.extractSessionIdFromUrl(target.getCodeUrl());
        if (StringUtils.hasText(sessionId)) {
            return stripeChannelGateway.retrieveCheckoutSession(payConfig, sessionId);
        }
        return stripeChannelGateway.findCheckoutSessionByPaymentNo(payConfig, target.getPaymentNo());
    }

    private PaymentOrder findQueryTargetPaymentOrder(String orderNo, String channelCode) {
        PaymentOrder active = paymentOrderRepository.findActiveByOrderNoAndChannel(orderNo, channelCode);
        if (active != null) {
            return active;
        }
        return paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(orderNo, channelCode);
    }

    private String resolvePaymentIntentId(PaymentAppConfig payConfig, String paymentNo, String orderNo, String channelCode) {
        PaymentOrder po = StringUtils.hasText(paymentNo)
            ? paymentOrderRepository.findByPaymentNo(paymentNo)
            : paymentOrderRepository.findLatestSuccessByOrderNoAndChannel(orderNo, channelCode);
        if (po == null) {
            return null;
        }
        if (StringUtils.hasText(po.getChannelOrderNo()) && po.getChannelOrderNo().startsWith("pi_")) {
            return po.getChannelOrderNo();
        }
        StripeSessionResult session = queryStripeSession(payConfig, po);
        return session == null ? null : session.paymentIntentId();
    }

    private String resolveStripeChannelCode(OrderInfo order) {
        if (order != null) {
            String cc = order.getPaymentChannelCode();
            if (PaymentConfigGateway.CHANNEL_APPLE_PAY.equals(cc)
                || PaymentConfigGateway.CHANNEL_GOOGLE_PAY.equals(cc)
                || PaymentConfigGateway.CHANNEL_STRIPE.equals(cc)) {
                return cc;
            }
            String pt = order.getPaymentType();
            if ("Apple Pay".equals(pt)) return PaymentConfigGateway.CHANNEL_APPLE_PAY;
            if ("Google Pay".equals(pt)) return PaymentConfigGateway.CHANNEL_GOOGLE_PAY;
        }
        return PaymentConfigGateway.CHANNEL_STRIPE;
    }

    private PaymentAppConfig resolveStripeAppConfig(OrderInfo order, String channelCode) {
        PaymentAppConfig cfg = null;
        if (order != null && order.getPaymentAppId() != null) {
            PaymentAppConfig byId = paymentConfigGateway.getAppConfig(order.getPaymentAppId());
            if (byId != null && channelCode.equals(byId.getChannelCode())) {
                cfg = byId;
            }
        }
        if (cfg == null) {
            cfg = paymentConfigGateway.getDefaultAppConfigByChannelCode(channelCode);
        }
        // Apple Pay / Google Pay 未单独填写 Stripe 密钥时，自动复用主 STRIPE 渠道的密钥
        if (cfg != null && !StringUtils.hasText(cfg.getStripeSecretKey())
            && !PaymentConfigGateway.CHANNEL_STRIPE.equals(channelCode)) {
            PaymentAppConfig master = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
            if (master != null && StringUtils.hasText(master.getStripeSecretKey())) {
                cfg.setStripeSecretKey(master.getStripeSecretKey());
                if (!StringUtils.hasText(cfg.getStripePublishableKey())) {
                    cfg.setStripePublishableKey(master.getStripePublishableKey());
                }
                if (!StringUtils.hasText(cfg.getStripeWebhookSecret())) {
                    cfg.setStripeWebhookSecret(master.getStripeWebhookSecret());
                }
            }
        }
        if (cfg == null) {
            return paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        }
        return cfg;
    }

    private String resolveRedirectUrl(String template, String fallback, String orderNo) {
        String base = StringUtils.hasText(template) ? template.trim() : fallback;
        return base.replace("{ORDER_NO}", orderNo);
    }

    private ChannelRefundState mapRefundState(String stripeStatus) {
        if ("succeeded".equalsIgnoreCase(stripeStatus)) {
            return ChannelRefundState.SUCCESS;
        }
        if ("failed".equalsIgnoreCase(stripeStatus) || "canceled".equalsIgnoreCase(stripeStatus)) {
            return ChannelRefundState.ABNORMAL;
        }
        return ChannelRefundState.PROCESSING;
    }

    private StripePayVO buildPayVO(String orderNo, PaymentOrder po, String channelCode,
                                   String sessionId, String checkoutUrl, PaymentAppConfig cfg) {
        StripePayVO vo = new StripePayVO();
        vo.setOrderNo(orderNo);
        vo.setPaymentNo(po.getPaymentNo());
        vo.setChannelCode(channelCode);
        vo.setSessionId(sessionId);
        vo.setCheckoutUrl(checkoutUrl);
        vo.setPublishableKey(cfg.getStripePublishableKey());
        vo.setExpireTime(po.getExpireTime());
        return vo;
    }
}
