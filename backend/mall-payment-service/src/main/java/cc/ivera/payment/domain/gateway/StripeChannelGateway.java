package cc.ivera.payment.domain.gateway;

import cc.ivera.payment.domain.model.PaymentAppConfig;

/**
 * Stripe 支付渠道网关端口：隔离 Stripe REST API v1 协议细节，保持纯领域端口无框架依赖。
 */
public interface StripeChannelGateway {

    /**
     * 创建 Stripe Checkout Session（托管收银台）。
     */
    StripeSessionResult createCheckoutSession(PaymentAppConfig config,
                                              String paymentNo,
                                              String orderNo,
                                              long amountFen,
                                              String productName,
                                              String successUrl,
                                              String cancelUrl);

    /**
     * 按 Session ID 查询 Checkout Session 状态。
     */
    StripeSessionResult retrieveCheckoutSession(PaymentAppConfig config, String sessionId);

    /**
     * 按 client_reference_id（paymentNo）查询最新的 Checkout Session。
     */
    StripeSessionResult findCheckoutSessionByPaymentNo(PaymentAppConfig config, String paymentNo);

    /**
     * 使未支付的 Checkout Session 过期（超时关单）。
     */
    void expireCheckoutSession(PaymentAppConfig config, String sessionId);

    /**
     * 发起 Stripe 退款（基于 PaymentIntent ID，携带 Idempotency-Key 保证幂等）。
     */
    StripeRefundResult createRefund(PaymentAppConfig config,
                                    String paymentIntentId,
                                    String refundNo,
                                    long amountFen,
                                    String reason);

    /**
     * 查询 Stripe 退款单状态。
     */
    StripeRefundResult retrieveRefund(PaymentAppConfig config, String refundId);

    /**
     * 按 PaymentIntent 与本地退款单号（metadata.refund_no）查询 Stripe 退款单。
     */
    StripeRefundResult findRefundByPaymentIntentAndRefundNo(PaymentAppConfig config,
                                                            String paymentIntentId,
                                                            String refundNo);

    /**
     * 按时间戳区间拉取 Stripe 支付流水（对账用）。
     */
    java.util.List<StripePaymentLedgerItem> listPaymentIntentsByTimeRange(PaymentAppConfig config,
                                                                          long startEpochSec,
                                                                          long endEpochSec);

    /**
     * 按时间戳区间拉取 Stripe 退款流水（对账用）。
     */
    java.util.List<StripeRefundLedgerItem> listRefundsByTimeRange(PaymentAppConfig config,
                                                                  long startEpochSec,
                                                                  long endEpochSec);

    record StripePaymentLedgerItem(
        String paymentIntentId,
        String orderNo,
        String paymentNo,
        String walletType,
        String status,
        Long amountReceived,
        Long createdEpochSec,
        String rawBody
    ) {
    }

    record StripeRefundLedgerItem(
        String refundId,
        String paymentIntentId,
        String walletType,
        String refundNo,
        String status,
        Long amount,
        Long createdEpochSec,
        String rawBody
    ) {
    }

    record StripeSessionResult(
        String sessionId,
        String checkoutUrl,
        String status,
        String paymentStatus,
        String paymentIntentId,
        Long amountTotal,
        String clientReferenceId,
        String rawBody
    ) {
    }

    record StripeRefundResult(
        String refundId,
        String status,
        Long amount,
        String failureReason,
        String rawBody
    ) {
    }
}
