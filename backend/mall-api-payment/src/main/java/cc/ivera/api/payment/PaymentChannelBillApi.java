package cc.ivera.api.payment;

import cc.ivera.payment.application.dto.ChannelBillPullResultDTO;

/**
 * 多渠道交易流水拉取契约：由 mall-bill-service 通过内部 Feign 调用 mall-payment-service，
 * 屏蔽各支付渠道（Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信）的认证与报文协议差异。
 */
public interface PaymentChannelBillApi {

    ChannelBillPullResultDTO pullChannelBill(String channelCode, String billDate);
}
