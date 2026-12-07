package cc.ivera.payment.domain.model;

/**
 * 支付应用配置模型 - 从数据库加载
 */
public class PaymentAppConfig {

    /**
     * 应用ID
     */
    private Long appId;

    /**
     * 应用名称
     */
    private String appName;

    /**
     * 应用编码
     */
    private String appCode;

    /**
     * 关联渠道ID
     */
    private Long channelId;

    /**
     * 渠道编码
     */
    private String channelCode;

    /**
     * 应用排序号（来自 t_payment_app.sort_order）
     */
    private Integer sortOrder;

    // ========== 微信支付配置 ==========

    /**
     * 公众号/小程序/APP的appid
     */
    private String appid;

    /**
     * 商户号
     */
    private String mchId;

    /**
     * 商户API证书序列号
     */
    private String mchSerialNo;

    /**
     * 商户私钥PEM内容（来自渠道表private_key列）
     */
    private String privateKey;

    /**
     * APIv3密钥
     */
    private String apiV3Key;

    /**
     * APIv2密钥
     */
    private String partnerKey;

    /**
     * 微信服务器地址
     */
    private String domain;

    /**
     * 微信支付通知地址
     */
    private String notifyUrl;

    // ========== 支付宝配置 ==========

    /**
     * 支付宝应用ID
     */
    private String alipayAppId;

    /**
     * 卖家ID
     */
    private String sellerId;

    /**
     * 支付宝网关地址
     */
    private String gatewayUrl;

    /**
     * 商户私钥
     */
    private String merchantPrivateKey;

    /**
     * 支付宝公钥
     */
    private String alipayPublicKey;

    /**
     * 内容密钥
     */
    private String contentKey;

    /**
     * 同步返回地址
     */
    private String returnUrl;

    /**
     * 支付宝通知地址
     */
    private String alipayNotifyUrl;

    // ========== 废弃标记 & YunGouOS 配置 ==========

    /**
     * 所属渠道是否已废弃（true 表示仅保留历史订单兼容，禁止新下单）
     */
    private boolean deprecated;

    /**
     * YunGouOS 商户号
     */
    private String yungouosMchId;

    /**
     * YunGouOS 商户签名密钥
     */
    private String yungouosKey;

    // ========== Stripe 配置 ==========

    /**
     * Stripe Secret Key（sk_test_.../sk_live_...）
     */
    private String stripeSecretKey;

    /**
     * Stripe Publishable Key（pk_test_.../pk_live_...）
     */
    private String stripePublishableKey;

    /**
     * Stripe Webhook 签名密钥（whsec_...）
     */
    private String stripeWebhookSecret;

    /**
     * Stripe API Base URL（默认 https://api.stripe.com）
     */
    private String stripeApiBaseUrl;

    /**
     * Stripe 结算币种（小写 ISO 4217，如 cny / usd）
     */
    private String stripeCurrency;

    /**
     * Stripe Checkout 支付成功跳转地址（支持 {ORDER_NO} 占位符）
     */
    private String stripeSuccessUrl;

    /**
     * Stripe Checkout 取消支付跳转地址（支持 {ORDER_NO} 占位符）
     */
    private String stripeCancelUrl;

    // ========== PayPal 配置 ==========

    private String paypalClientId;

    private String paypalClientSecret;

    private String paypalWebhookId;

    private String paypalApiBaseUrl;

    private String paypalCurrency;

    private String paypalReturnUrl;

    private String paypalCancelUrl;

    // ========== Getters and Setters ==========

    public Long getAppId() {
        return appId;
    }

    public void setAppId(Long appId) {
        this.appId = appId;
    }

    public String getAppName() {
        return appName;
    }

    public void setAppName(String appName) {
        this.appName = appName;
    }

    public String getAppCode() {
        return appCode;
    }

    public void setAppCode(String appCode) {
        this.appCode = appCode;
    }

    public Long getChannelId() {
        return channelId;
    }

    public void setChannelId(Long channelId) {
        this.channelId = channelId;
    }

    public String getChannelCode() {
        return channelCode;
    }

    public void setChannelCode(String channelCode) {
        this.channelCode = channelCode;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public String getAppid() {
        return appid;
    }

    public void setAppid(String appid) {
        this.appid = appid;
    }

    public String getMchId() {
        return mchId;
    }

    public void setMchId(String mchId) {
        this.mchId = mchId;
    }

    public String getMchSerialNo() {
        return mchSerialNo;
    }

    public void setMchSerialNo(String mchSerialNo) {
        this.mchSerialNo = mchSerialNo;
    }

    public String getPrivateKey() {
        return privateKey;
    }

    public void setPrivateKey(String privateKey) {
        this.privateKey = privateKey;
    }

    public String getApiV3Key() {
        return apiV3Key;
    }

    public void setApiV3Key(String apiV3Key) {
        this.apiV3Key = apiV3Key;
    }

    public String getPartnerKey() {
        return partnerKey;
    }

    public void setPartnerKey(String partnerKey) {
        this.partnerKey = partnerKey;
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public String getNotifyUrl() {
        return notifyUrl;
    }

    public void setNotifyUrl(String notifyUrl) {
        this.notifyUrl = notifyUrl;
    }

    public String getAlipayAppId() {
        return alipayAppId;
    }

    public void setAlipayAppId(String alipayAppId) {
        this.alipayAppId = alipayAppId;
    }

    public String getSellerId() {
        return sellerId;
    }

    public void setSellerId(String sellerId) {
        this.sellerId = sellerId;
    }

    public String getGatewayUrl() {
        return gatewayUrl;
    }

    public void setGatewayUrl(String gatewayUrl) {
        this.gatewayUrl = gatewayUrl;
    }

    public String getMerchantPrivateKey() {
        return merchantPrivateKey;
    }

    public void setMerchantPrivateKey(String merchantPrivateKey) {
        this.merchantPrivateKey = merchantPrivateKey;
    }

    public String getAlipayPublicKey() {
        return alipayPublicKey;
    }

    public void setAlipayPublicKey(String alipayPublicKey) {
        this.alipayPublicKey = alipayPublicKey;
    }

    public String getContentKey() {
        return contentKey;
    }

    public void setContentKey(String contentKey) {
        this.contentKey = contentKey;
    }

    public String getReturnUrl() {
        return returnUrl;
    }

    public void setReturnUrl(String returnUrl) {
        this.returnUrl = returnUrl;
    }

    public String getAlipayNotifyUrl() {
        return alipayNotifyUrl;
    }

    public void setAlipayNotifyUrl(String alipayNotifyUrl) {
        this.alipayNotifyUrl = alipayNotifyUrl;
    }

    public boolean isDeprecated() {
        return deprecated;
    }

    public void setDeprecated(boolean deprecated) {
        this.deprecated = deprecated;
    }

    public String getYungouosMchId() {
        return yungouosMchId;
    }

    public void setYungouosMchId(String yungouosMchId) {
        this.yungouosMchId = yungouosMchId;
    }

    public String getYungouosKey() {
        return yungouosKey;
    }

    public void setYungouosKey(String yungouosKey) {
        this.yungouosKey = yungouosKey;
    }

    public String getStripeSecretKey() {
        return stripeSecretKey;
    }

    public void setStripeSecretKey(String stripeSecretKey) {
        this.stripeSecretKey = stripeSecretKey;
    }

    public String getStripePublishableKey() {
        return stripePublishableKey;
    }

    public void setStripePublishableKey(String stripePublishableKey) {
        this.stripePublishableKey = stripePublishableKey;
    }

    public String getStripeWebhookSecret() {
        return stripeWebhookSecret;
    }

    public void setStripeWebhookSecret(String stripeWebhookSecret) {
        this.stripeWebhookSecret = stripeWebhookSecret;
    }

    public String getStripeApiBaseUrl() {
        return stripeApiBaseUrl;
    }

    public void setStripeApiBaseUrl(String stripeApiBaseUrl) {
        this.stripeApiBaseUrl = stripeApiBaseUrl;
    }

    public String getStripeCurrency() {
        return stripeCurrency;
    }

    public void setStripeCurrency(String stripeCurrency) {
        this.stripeCurrency = stripeCurrency;
    }

    public String getStripeSuccessUrl() {
        return stripeSuccessUrl;
    }

    public void setStripeSuccessUrl(String stripeSuccessUrl) {
        this.stripeSuccessUrl = stripeSuccessUrl;
    }

    public String getStripeCancelUrl() {
        return stripeCancelUrl;
    }

    public void setStripeCancelUrl(String stripeCancelUrl) {
        this.stripeCancelUrl = stripeCancelUrl;
    }

    public String getPaypalClientId() {
        return paypalClientId;
    }

    public void setPaypalClientId(String paypalClientId) {
        this.paypalClientId = paypalClientId;
    }

    public String getPaypalClientSecret() {
        return paypalClientSecret;
    }

    public void setPaypalClientSecret(String paypalClientSecret) {
        this.paypalClientSecret = paypalClientSecret;
    }

    public String getPaypalWebhookId() {
        return paypalWebhookId;
    }

    public void setPaypalWebhookId(String paypalWebhookId) {
        this.paypalWebhookId = paypalWebhookId;
    }

    public String getPaypalApiBaseUrl() {
        return paypalApiBaseUrl;
    }

    public void setPaypalApiBaseUrl(String paypalApiBaseUrl) {
        this.paypalApiBaseUrl = paypalApiBaseUrl;
    }

    public String getPaypalCurrency() {
        return paypalCurrency;
    }

    public void setPaypalCurrency(String paypalCurrency) {
        this.paypalCurrency = paypalCurrency;
    }

    public String getPaypalReturnUrl() {
        return paypalReturnUrl;
    }

    public void setPaypalReturnUrl(String paypalReturnUrl) {
        this.paypalReturnUrl = paypalReturnUrl;
    }

    public String getPaypalCancelUrl() {
        return paypalCancelUrl;
    }

    public void setPaypalCancelUrl(String paypalCancelUrl) {
        this.paypalCancelUrl = paypalCancelUrl;
    }
}
