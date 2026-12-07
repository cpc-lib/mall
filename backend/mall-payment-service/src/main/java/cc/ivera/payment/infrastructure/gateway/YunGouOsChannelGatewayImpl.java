package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.YunGouOsChannelGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.policy.YunGouOsSignPolicy;
import cc.ivera.shared.domain.exception.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * YunGouOS 渠道网关实现。
 */
@Component
public class YunGouOsChannelGatewayImpl implements YunGouOsChannelGateway {

    private static final String DEFAULT_DOMAIN = "https://api.yungouos.com";

    private static final String PATH_WX_NATIVE_PAY = "/api/pay/wxpay/nativePay";
    private static final String PATH_ALI_NATIVE_PAY = "/api/pay/alipay/nativePay";
    private static final String PATH_QUERY_ORDER = "/api/system/order/getPayOrderInfo";
    private static final String PATH_WX_CLOSE_ORDER = "/api/pay/wxpay/closeOrder";
    private static final String PATH_ALI_CLOSE_ORDER = "/api/pay/alipay/closeOrder";
    private static final String PATH_WX_REFUND = "/api/pay/wxpay/refundOrder";
    private static final String PATH_ALI_REFUND = "/api/pay/alipay/refundOrder";
    private static final String PATH_WX_REFUND_QUERY = "/api/pay/wxpay/getRefundResult";
    private static final String PATH_ALI_REFUND_QUERY = "/api/pay/alipay/getRefundResult";

    private final YunGouOsHttpClient httpClient;

    public YunGouOsChannelGatewayImpl(YunGouOsHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public String nativePay(PaymentAppConfig config,
                            String channelCode,
                            String outTradeNo,
                            String totalFeeYuan,
                            String body,
                            String attach,
                            String notifyUrl) {
        String mchId = requiredMchId(config);
        String key = requiredKey(config);

        Map<String, String> signParams = new LinkedHashMap<>();
        signParams.put("out_trade_no", outTradeNo);
        signParams.put("total_fee", totalFeeYuan);
        signParams.put("mch_id", mchId);
        signParams.put("body", body);

        Map<String, String> form = new LinkedHashMap<>(signParams);
        form.put("type", "1");
        if (StringUtils.hasText(attach)) {
            form.put("attach", attach);
        }
        if (StringUtils.hasText(notifyUrl)) {
            form.put("notify_url", notifyUrl);
        }
        form.put("sign", YunGouOsSignPolicy.sign(signParams, key));

        String path = isAlipay(channelCode) ? PATH_ALI_NATIVE_PAY : PATH_WX_NATIVE_PAY;
        JsonNode root = httpClient.postForm(resolveDomain(config) + path, form, "YunGouOS Native下单");
        String codeUrl = root.path("data").asText("");
        if (!StringUtils.hasText(codeUrl)) {
            throw new BizException("YunGouOS Native下单响应缺少二维码链接");
        }
        return codeUrl;
    }

    @Override
    public OrderQueryResult queryOrder(PaymentAppConfig config, String outTradeNo) {
        String mchId = requiredMchId(config);
        String key = requiredKey(config);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("out_trade_no", outTradeNo);
        params.put("mch_id", mchId);
        params.put("sign", YunGouOsSignPolicy.sign(params, key));

        JsonNode root = httpClient.getQuery(resolveDomain(config) + PATH_QUERY_ORDER, params, "YunGouOS 订单查询");
        JsonNode data = root.path("data");
        String payStatus = data.path("payStatus").asText("0");
        boolean paid = "1".equals(payStatus);
        return new OrderQueryResult(
            paid,
            payStatus,
            textOrNull(data, "orderNo"),
            textOrNull(data, "payNo"),
            textOrNull(data, "money"),
            textOrNull(data, "payTime"),
            root.toString()
        );
    }

    @Override
    public void closeOrder(PaymentAppConfig config, String channelCode, String outTradeNo) {
        String mchId = requiredMchId(config);
        String key = requiredKey(config);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("out_trade_no", outTradeNo);
        params.put("mch_id", mchId);
        params.put("sign", YunGouOsSignPolicy.sign(params, key));

        String path = isAlipay(channelCode) ? PATH_ALI_CLOSE_ORDER : PATH_WX_CLOSE_ORDER;
        httpClient.postForm(resolveDomain(config) + path, params, "YunGouOS 关单");
    }

    @Override
    public RefundSubmitResult refundOrder(PaymentAppConfig config,
                                          String channelCode,
                                          String outTradeNo,
                                          String outTradeRefundNo,
                                          String refundMoneyYuan,
                                          String refundDesc,
                                          String notifyUrl) {
        String mchId = requiredMchId(config);
        String key = requiredKey(config);

        Map<String, String> signParams = new LinkedHashMap<>();
        signParams.put("out_trade_no", outTradeNo);
        signParams.put("mch_id", mchId);
        signParams.put("money", refundMoneyYuan);

        Map<String, String> form = new LinkedHashMap<>(signParams);
        if (StringUtils.hasText(outTradeRefundNo)) {
            form.put("out_trade_refund_no", outTradeRefundNo);
        }
        if (StringUtils.hasText(refundDesc)) {
            form.put("refund_desc", refundDesc);
        }
        if (StringUtils.hasText(notifyUrl)) {
            form.put("notify_url", notifyUrl);
        }
        form.put("sign", YunGouOsSignPolicy.sign(signParams, key));

        String path = isAlipay(channelCode) ? PATH_ALI_REFUND : PATH_WX_REFUND;
        JsonNode root = httpClient.postForm(resolveDomain(config) + path, form, "YunGouOS 退款申请");
        JsonNode data = root.path("data");
        return new RefundSubmitResult(
            textOrNull(data, "refundNo"),
            textOrNull(data, "refundMoney"),
            root.toString()
        );
    }

    @Override
    public RefundQueryResult queryRefund(PaymentAppConfig config, String channelCode, String refundNo) {
        String mchId = requiredMchId(config);
        String key = requiredKey(config);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("refund_no", refundNo);
        params.put("mch_id", mchId);
        params.put("sign", YunGouOsSignPolicy.sign(params, key));

        String path = isAlipay(channelCode) ? PATH_ALI_REFUND_QUERY : PATH_WX_REFUND_QUERY;
        JsonNode root = httpClient.getQuery(resolveDomain(config) + path, params, "YunGouOS 退款查询");
        JsonNode data = root.path("data");
        return new RefundQueryResult(
            data.path("refundStatus").asText(""),
            textOrNull(data, "refundNo"),
            textOrNull(data, "refundMoney"),
            textOrNull(data, "refundTime"),
            root.toString()
        );
    }

    private boolean isAlipay(String channelCode) {
        return PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(channelCode);
    }

    private String resolveDomain(PaymentAppConfig config) {
        String domain = config == null ? null : config.getDomain();
        if (!StringUtils.hasText(domain)) {
            return DEFAULT_DOMAIN;
        }
        String trimmed = domain.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private String requiredMchId(PaymentAppConfig config) {
        if (config == null || !StringUtils.hasText(config.getYungouosMchId())) {
            throw new BizException("YunGouOS 商户号未配置");
        }
        return config.getYungouosMchId().trim();
    }

    private String requiredKey(PaymentAppConfig config) {
        if (config == null || !StringUtils.hasText(config.getYungouosKey())) {
            throw new BizException("YunGouOS 商户签名密钥未配置");
        }
        return config.getYungouosKey().trim();
    }

    private String textOrNull(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        JsonNode child = node.path(field);
        if (child.isMissingNode() || child.isNull()) {
            return null;
        }
        String text = child.asText();
        return StringUtils.hasText(text) ? text : null;
    }
}
