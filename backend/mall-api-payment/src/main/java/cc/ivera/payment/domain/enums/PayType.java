package cc.ivera.payment.domain.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

@AllArgsConstructor
@Getter
public enum PayType {
    /**
     * Stripe 在线支付（当前主用渠道）
     */
    STRIPE("Stripe"),

    /**
     * Apple Pay（经 Stripe Checkout Wallet 结算）
     */
    APPLE_PAY("Apple Pay"),

    /**
     * Google Pay（经 Stripe Checkout Wallet 结算）
     */
    GOOGLE_PAY("Google Pay"),

    /**
     * PayPal（原生 PayPal REST API v2）
     */
    PAYPAL("PayPal"),

    /**
     * YunGouOS 微信支付（已废弃，仅保留历史订单兼容）
     */
    @Deprecated(forRemoval = false)
    YUNGOUOS_WXPAY("云购OS微信"),

    /**
     * YunGouOS 支付宝支付（已废弃，仅保留历史订单兼容）
     */
    @Deprecated(forRemoval = false)
    YUNGOUOS_ALIPAY("云购OS支付宝"),

    /**
     * 微信（直连旧渠道，已废弃，仅保留历史订单兼容）
     */
    @Deprecated(forRemoval = false)
    WXPAY("微信"),

    /**
     * 支付宝（直连旧渠道，已废弃，仅保留历史订单兼容）
     */
    @Deprecated(forRemoval = false)
    ALIPAY("支付宝");

    /**
     * 类型
     */
    private final String type;
}
