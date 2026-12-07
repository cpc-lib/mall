package cc.ivera.api.payment;

import cc.ivera.payment.application.dto.PayPalPayVO;
import cc.ivera.payment.application.dto.StripePayVO;
import cc.ivera.payment.application.dto.WxPayNativeVO;
import cc.ivera.payment.application.dto.YunGouOsPayVO;

/**
 * 收银台支付发起契约：订单侧只负责校验可支付，渠道下单由支付服务完成。
 */
public interface PaymentCheckoutApi {

    StripePayVO createStripeCheckout(String orderNo);

    PayPalPayVO createPayPalOrder(String orderNo);

    @Deprecated(forRemoval = false)
    String createAliPayForm(String orderNo);

    @Deprecated(forRemoval = false)
    WxPayNativeVO createWxPayNative(String orderNo);

    @Deprecated(forRemoval = false)
    YunGouOsPayVO createYunGouOsNative(String orderNo, String channelCode);
}
