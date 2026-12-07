package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.api.payment.PaymentCheckoutApi;
import cc.ivera.payment.application.AliPayService;
import cc.ivera.payment.application.PayPalPayService;
import cc.ivera.payment.application.StripePayService;
import cc.ivera.payment.application.YunGouOsPayService;
import cc.ivera.payment.application.dto.PayPalPayVO;
import cc.ivera.payment.application.dto.StripePayVO;
import cc.ivera.payment.application.dto.WxPayNativeVO;
import cc.ivera.payment.application.dto.YunGouOsPayVO;
import cc.ivera.payment.application.wxpay.WxPayOrderFacade;
import org.springframework.stereotype.Component;

/**
 * 收银台支付发起本地实现：暴露给 BFF 的远程适配器调用。
 */
@Component
public class PaymentCheckoutInternalApiAdapter implements PaymentCheckoutApi {

    private final AliPayService aliPayService;

    private final WxPayOrderFacade wxPayOrderFacade;

    private final YunGouOsPayService yunGouOsPayService;

    private final StripePayService stripePayService;

    private final PayPalPayService payPalPayService;

    public PaymentCheckoutInternalApiAdapter(AliPayService aliPayService,
                                             WxPayOrderFacade wxPayOrderFacade,
                                             YunGouOsPayService yunGouOsPayService,
                                             StripePayService stripePayService,
                                             PayPalPayService payPalPayService) {
        this.aliPayService = aliPayService;
        this.wxPayOrderFacade = wxPayOrderFacade;
        this.yunGouOsPayService = yunGouOsPayService;
        this.stripePayService = stripePayService;
        this.payPalPayService = payPalPayService;
    }

    @Override
    public StripePayVO createStripeCheckout(String orderNo) {
        return stripePayService.createCheckoutByOrderNo(orderNo);
    }

    @Override
    public PayPalPayVO createPayPalOrder(String orderNo) {
        return payPalPayService.createOrderByOrderNo(orderNo);
    }

    @Override
    @Deprecated(forRemoval = false)
    public String createAliPayForm(String orderNo) {
        return aliPayService.tradeCreateByOrderNo(orderNo);
    }

    @Override
    @Deprecated(forRemoval = false)
    public WxPayNativeVO createWxPayNative(String orderNo) {
        return wxPayOrderFacade.nativePayByOrderNo(orderNo);
    }

    @Override
    @Deprecated(forRemoval = false)
    public YunGouOsPayVO createYunGouOsNative(String orderNo, String channelCode) {
        return yunGouOsPayService.nativePayByOrderNo(orderNo, channelCode);
    }
}
