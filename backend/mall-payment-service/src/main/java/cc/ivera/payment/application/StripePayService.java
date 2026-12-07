package cc.ivera.payment.application;

import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.StripePayVO;

/**
 * Stripe 支付应用服务：Checkout Session 下单、Webhook 异步通知、查单/超时关单与退款。
 */
public interface StripePayService extends ChannelPaymentQueryHandler {

    /**
     * 按业务订单号创建（或复用）Stripe Checkout Session。
     */
    StripePayVO createCheckoutByOrderNo(String orderNo);

    /**
     * 处理 Stripe Webhook 异步通知（强制校验 Stripe-Signature 签名与金额一致）。
     *
     * @return true=验签通过且处理完成；false=签名无效或配置缺失
     */
    boolean processWebhook(String rawPayload, String sigHeader);

    /**
     * 超时关单核对：先查本地成交与 Stripe Session 状态，已支付则补录成交，未支付则使 Session 过期并关单。
     */
    void checkOrderStatus(String orderNo);

    /**
     * 发起 Stripe 渠道退款。
     */
    ChannelRefundResult executeRefund(ChannelRefundCommand command);

    /**
     * 查询 Stripe 退款状态。
     */
    ChannelRefundStatus queryRefund(ChannelRefundQuery query);

    /**
     * 同步 Stripe 退款状态（供退款状态同步消费/扫描使用）。
     */
    ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query);

    /**
     * 处理 Stripe 退款 Webhook：严格校验 Stripe-Signature 签名，解析退款事件并写 Outbox 中继，
     * 返回统一退款同步结果。验签失败抛出 {@link cc.ivera.shared.domain.exception.BizException}。
     */
    ChannelRefundSyncResult processRefundWebhook(String rawPayload, String sigHeader);
}
