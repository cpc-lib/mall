package cc.ivera.payment.domain.gateway;

import cc.ivera.payment.domain.model.PaymentAppConfig;

import java.util.Map;

/**
 * PayPal REST API v2 渠道网关端口（纯领域接口，无框架依赖）。
 */
public interface PayPalChannelGateway {

    PayPalOrderResult createOrder(PaymentAppConfig config,
                                  String paymentNo,
                                  String orderNo,
                                  String amountValue,
                                  String currency,
                                  String description,
                                  String returnUrl,
                                  String cancelUrl);

    PayPalOrderResult getOrder(PaymentAppConfig config, String paypalOrderId);

    PayPalOrderResult captureOrder(PaymentAppConfig config, String paypalOrderId);

    boolean verifyWebhookSignature(PaymentAppConfig config, Map<String, String> headers, String rawBody);

    PayPalRefundResult refundCapture(PaymentAppConfig config,
                                     String captureId,
                                     String refundNo,
                                     String amountValue,
                                     String currency,
                                     String note);

    PayPalRefundResult getRefund(PaymentAppConfig config, String paypalRefundId);

    /**
     * 按时间区间拉取 PayPal Transaction Search API v1 交易流水（对账用）。
     */
    java.util.List<PayPalTransactionItem> listTransactionsByTimeRange(PaymentAppConfig config,
                                                                      String startIso,
                                                                      String endIso);

    record PayPalTransactionItem(
        String transactionId,
        String referenceId,
        String customField,
        String invoiceId,
        String eventCode,
        String status,
        String amountValue,
        String feeValue,
        String updatedDate,
        String rawBody
    ) {
    }

    record PayPalOrderResult(
        String paypalOrderId,
        String status,
        String approveUrl,
        String captureId,
        String captureAmountValue,
        String referenceId,
        String rawBody
    ) {
    }

    record PayPalRefundResult(
        String refundId,
        String status,
        String amountValue,
        String rawBody
    ) {
    }
}
