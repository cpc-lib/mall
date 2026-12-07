package cc.ivera.payment.domain.gateway;

import cc.ivera.payment.domain.model.PaymentAppConfig;

/**
 * YunGouOS 支付渠道领域端口：屏蔽 HTTP 表单协议与 JSON 解析细节。
 */
public interface YunGouOsChannelGateway {

    /**
     * 发起 Native 扫码支付，返回二维码内容链接（code_url）。
     */
    String nativePay(PaymentAppConfig config,
                     String channelCode,
                     String outTradeNo,
                     String totalFeeYuan,
                     String body,
                     String attach,
                     String notifyUrl);

    /**
     * 主动查询订单支付状态。
     */
    OrderQueryResult queryOrder(PaymentAppConfig config, String outTradeNo);

    /**
     * 关闭未支付订单。
     */
    void closeOrder(PaymentAppConfig config, String channelCode, String outTradeNo);

    /**
     * 发起订单退款。
     */
    RefundSubmitResult refundOrder(PaymentAppConfig config,
                                   String channelCode,
                                   String outTradeNo,
                                   String outTradeRefundNo,
                                   String refundMoneyYuan,
                                   String refundDesc,
                                   String notifyUrl);

    /**
     * 查询退款结果。
     */
    RefundQueryResult queryRefund(PaymentAppConfig config, String channelCode, String refundNo);

    record OrderQueryResult(
        boolean paid,
        String payStatusRaw,
        String orderNo,
        String payNo,
        String moneyYuan,
        String payTime,
        String rawBody
    ) {
    }

    record RefundSubmitResult(
        String channelRefundNo,
        String refundMoneyYuan,
        String rawBody
    ) {
    }

    record RefundQueryResult(
        String refundStatus,
        String channelRefundNo,
        String refundMoneyYuan,
        String refundTime,
        String rawBody
    ) {
    }
}
