package cc.ivera.payment.application.dto;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Data
public class PaymentChannelRequest {

    @NotBlank(message = "渠道名称不能为空")
    @Size(max = 64, message = "渠道名称长度不能超过64个字符")
    private String channelName;

    @NotBlank(message = "渠道编码不能为空")
    @Size(max = 32, message = "渠道编码长度不能超过32个字符")
    private String channelCode;

    @Size(max = 16, message = "渠道状态长度不能超过16个字符")
    private String channelStatus;

    /**
     * 是否已废弃：0-否，1-是
     */
    @Size(max = 1, message = "废弃标记只能为0或1")
    private String deprecated;

    @Size(max = 255, message = "渠道描述长度不能超过255个字符")
    private String channelDesc;

    /**
     * 渠道公共参数，JSON 对象字符串，例如：{"domain":"https://api.mch.weixin.qq.com","notifyUrl":"..."}
     */
    private String configParams;

    // ========== 微信商户信息（WXPAY 渠道） ==========

    @Size(max = 64, message = "微信appid长度不能超过64个字符")
    private String appid;

    @Size(max = 32, message = "微信商户号长度不能超过32个字符")
    private String mchId;

    @Size(max = 64, message = "微信商户API证书序列号长度不能超过64个字符")
    private String mchSerialNo;

    /**
     * 微信商户私钥PEM内容
     */
    private String privateKey;

    @Size(max = 128, message = "微信APIv3密钥长度不能超过128个字符")
    private String apiV3Key;

    @Size(max = 128, message = "微信APIv2密钥长度不能超过128个字符")
    private String partnerKey;

    // ========== 支付宝商户信息（ALIPAY 渠道） ==========

    @Size(max = 64, message = "支付宝appId长度不能超过64个字符")
    private String alipayAppId;

    @Size(max = 64, message = "支付宝卖家PID长度不能超过64个字符")
    private String sellerId;

    /**
     * 支付宝应用私钥（base64）
     */
    private String merchantPrivateKey;

    /**
     * 支付宝公钥（base64）
     */
    private String alipayPublicKey;

    // ========== YunGouOS 商户信息（YUNGOUOS_WXPAY / YUNGOUOS_ALIPAY 渠道） ==========

    @Size(max = 64, message = "YunGouOS商户号长度不能超过64个字符")
    private String yungouosMchId;

    @Size(max = 256, message = "YunGouOS商户密钥长度不能超过256个字符")
    private String yungouosKey;

    // ========== Stripe 商户信息（STRIPE 渠道） ==========

    @Size(max = 256, message = "Stripe Secret Key 长度不能超过256个字符")
    private String stripeSecretKey;

    @Size(max = 256, message = "Stripe Publishable Key 长度不能超过256个字符")
    private String stripePublishableKey;

    @Size(max = 256, message = "Stripe Webhook Secret 长度不能超过256个字符")
    private String stripeWebhookSecret;

    // ========== PayPal 商户信息（PAYPAL 渠道） ==========

    @Size(max = 256, message = "PayPal Client ID 长度不能超过256个字符")
    private String paypalClientId;

    @Size(max = 256, message = "PayPal Client Secret 长度不能超过256个字符")
    private String paypalClientSecret;

    @Size(max = 128, message = "PayPal Webhook ID 长度不能超过128个字符")
    private String paypalWebhookId;

    private Integer sortOrder;
}
