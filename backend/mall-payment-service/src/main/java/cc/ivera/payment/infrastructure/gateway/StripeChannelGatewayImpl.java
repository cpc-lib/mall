package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.payment.domain.gateway.StripeChannelGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.shared.domain.exception.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stripe REST API v1 独立 HTTP 客户端适配器（不走 Feign，使用 JDK HttpClient + Bearer Secret Key）。
 */
@Component
@Slf4j
public class StripeChannelGatewayImpl implements StripeChannelGateway {

    private static final String DEFAULT_API_BASE = "https://api.stripe.com";
    private static final String DEFAULT_CURRENCY = "cny";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public StripeChannelGatewayImpl(ObjectMapper objectMapper) {
        this(objectMapper, HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build());
    }

    StripeChannelGatewayImpl(ObjectMapper objectMapper, HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public StripeSessionResult createCheckoutSession(PaymentAppConfig config,
                                                     String paymentNo,
                                                     String orderNo,
                                                     long amountFen,
                                                     String productName,
                                                     String successUrl,
                                                     String cancelUrl) {
        String currency = StringUtils.hasText(config.getStripeCurrency())
            ? config.getStripeCurrency().trim().toLowerCase()
            : DEFAULT_CURRENCY;

        Map<String, String> form = new LinkedHashMap<>();
        form.put("mode", "payment");
        form.put("client_reference_id", paymentNo);
        form.put("success_url", successUrl);
        form.put("cancel_url", cancelUrl);
        form.put("line_items[0][price_data][currency]", currency);
        form.put("line_items[0][price_data][unit_amount]", String.valueOf(amountFen));
        form.put("line_items[0][price_data][product_data][name]", productName);
        form.put("line_items[0][quantity]", "1");
        form.put("metadata[order_no]", orderNo);
        form.put("metadata[payment_no]", paymentNo);
        form.put("payment_intent_data[metadata][order_no]", orderNo);
        form.put("payment_intent_data[metadata][payment_no]", paymentNo);

        JsonNode node = postForm(config, "/v1/checkout/sessions", form, "checkout-" + paymentNo);
        return parseSession(node);
    }

    @Override
    public StripeSessionResult retrieveCheckoutSession(PaymentAppConfig config, String sessionId) {
        JsonNode node = get(config, "/v1/checkout/sessions/" + urlEncode(sessionId));
        return parseSession(node);
    }

    @Override
    public StripeSessionResult findCheckoutSessionByPaymentNo(PaymentAppConfig config, String paymentNo) {
        JsonNode root = get(config, "/v1/checkout/sessions?limit=1&client_reference_id=" + urlEncode(paymentNo));
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            return null;
        }
        return parseSession(data.get(0));
    }

    @Override
    public void expireCheckoutSession(PaymentAppConfig config, String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            return;
        }
        try {
            postForm(config, "/v1/checkout/sessions/" + urlEncode(sessionId) + "/expire",
                Map.of(), "expire-" + sessionId);
        } catch (BizException e) {
            log.warn("Stripe Checkout Session 过期调用返回异常（可能已过期或已支付），sessionId={}, msg={}",
                sessionId, e.getMessage());
        }
    }

    @Override
    public StripeRefundResult createRefund(PaymentAppConfig config,
                                           String paymentIntentId,
                                           String refundNo,
                                           long amountFen,
                                           String reason) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("payment_intent", paymentIntentId);
        form.put("amount", String.valueOf(amountFen));
        form.put("metadata[refund_no]", refundNo);
        if (StringUtils.hasText(reason)) {
            form.put("metadata[reason]", reason.length() > 200 ? reason.substring(0, 200) : reason);
        }
        JsonNode node = postForm(config, "/v1/refunds", form, "refund-" + refundNo);
        return parseRefund(node);
    }

    @Override
    public StripeRefundResult retrieveRefund(PaymentAppConfig config, String refundId) {
        JsonNode node = get(config, "/v1/refunds/" + urlEncode(refundId));
        return parseRefund(node);
    }

    @Override
    public StripeRefundResult findRefundByPaymentIntentAndRefundNo(PaymentAppConfig config,
                                                                   String paymentIntentId,
                                                                   String refundNo) {
        JsonNode root = get(config, "/v1/refunds?limit=100&payment_intent=" + urlEncode(paymentIntentId));
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            return null;
        }
        for (JsonNode item : data) {
            if (refundNo.equals(item.path("metadata").path("refund_no").asText(""))) {
                return parseRefund(item);
            }
        }
        return null;
    }

    @Override
    public java.util.List<StripePaymentLedgerItem> listPaymentIntentsByTimeRange(PaymentAppConfig config,
                                                                                 long startEpochSec,
                                                                                 long endEpochSec) {
        java.util.List<StripePaymentLedgerItem> items = new java.util.ArrayList<>();
        String startingAfter = null;
        for (int page = 0; page < 20; page++) {
            String path = "/v1/payment_intents?limit=100&created[gte]=" + startEpochSec
                + "&created[lt]=" + endEpochSec
                + (startingAfter != null ? "&starting_after=" + urlEncode(startingAfter) : "");
            JsonNode root = get(config, path);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.isEmpty()) {
                break;
            }
            for (JsonNode pi : data) {
                String id = textOrNull(pi, "id");
                String orderNo = pi.path("metadata").path("order_no").asText(null);
                String paymentNo = pi.path("metadata").path("payment_no").asText(null);
                String walletType = pi.path("payment_method_details").path("card").path("wallet").path("type").asText(null);
                Long amount = pi.hasNonNull("amount_received") ? pi.path("amount_received").asLong() : pi.path("amount").asLong(0L);
                Long created = pi.hasNonNull("created") ? pi.path("created").asLong() : 0L;
                items.add(new StripePaymentLedgerItem(
                    id, orderNo, paymentNo, walletType, textOrNull(pi, "status"), amount, created, pi.toString()
                ));
                startingAfter = id;
            }
            if (!root.path("has_more").asBoolean(false)) {
                break;
            }
        }
        return items;
    }

    @Override
    public java.util.List<StripeRefundLedgerItem> listRefundsByTimeRange(PaymentAppConfig config,
                                                                         long startEpochSec,
                                                                         long endEpochSec) {
        java.util.List<StripeRefundLedgerItem> items = new java.util.ArrayList<>();
        String startingAfter = null;
        for (int page = 0; page < 20; page++) {
            String path = "/v1/refunds?limit=100&created[gte]=" + startEpochSec
                + "&created[lt]=" + endEpochSec
                + "&expand[]=data.payment_intent"
                + (startingAfter != null ? "&starting_after=" + urlEncode(startingAfter) : "");
            JsonNode root = get(config, path);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.isEmpty()) {
                break;
            }
            for (JsonNode rf : data) {
                String id = textOrNull(rf, "id");
                JsonNode piNode = rf.path("payment_intent");
                String pi = piNode.isTextual() ? piNode.asText() : piNode.path("id").asText(null);
                String walletType = piNode.path("payment_method_details").path("card").path("wallet").path("type").asText(null);
                String refundNo = rf.path("metadata").path("refund_no").asText(null);
                Long amount = rf.hasNonNull("amount") ? rf.path("amount").asLong() : 0L;
                Long created = rf.hasNonNull("created") ? rf.path("created").asLong() : 0L;
                items.add(new StripeRefundLedgerItem(
                    id, pi, walletType, refundNo, textOrNull(rf, "status"), amount, created, rf.toString()
                ));
                startingAfter = id;
            }
            if (!root.path("has_more").asBoolean(false)) {
                break;
            }
        }
        return items;
    }

    private JsonNode postForm(PaymentAppConfig config, String path, Map<String, String> form, String idempotencyKey) {
        String secretKey = requireSecretKey(config);
        String body = encodeForm(form);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(resolveApiBase(config) + path))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer " + secretKey)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (StringUtils.hasText(idempotencyKey)) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        return send(builder.build(), path);
    }

    private JsonNode get(PaymentAppConfig config, String path) {
        String secretKey = requireSecretKey(config);
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(resolveApiBase(config) + path))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer " + secretKey)
            .GET()
            .build();
        return send(request, path);
    }

    private JsonNode send(HttpRequest request, String path) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String raw = response.body();
            JsonNode json = StringUtils.hasText(raw) ? objectMapper.readTree(raw) : objectMapper.createObjectNode();
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errMsg = json.path("error").path("message").asText(raw);
                log.warn("Stripe API 调用失败，path={}, status={}, error={}", path, response.statusCode(), errMsg);
                throw new BizException("Stripe 支付渠道调用失败：" + errMsg);
            }
            return json;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("Stripe API 网络异常，path={}", path, e);
            throw new BizException("Stripe 支付渠道通信异常：" + e.getMessage());
        }
    }

    private StripeSessionResult parseSession(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        String pi = node.path("payment_intent").isTextual()
            ? node.path("payment_intent").asText()
            : node.path("payment_intent").path("id").asText(null);
        Long amountTotal = node.hasNonNull("amount_total") ? node.path("amount_total").asLong() : null;
        return new StripeSessionResult(
            textOrNull(node, "id"),
            textOrNull(node, "url"),
            textOrNull(node, "status"),
            textOrNull(node, "payment_status"),
            pi,
            amountTotal,
            textOrNull(node, "client_reference_id"),
            node.toString()
        );
    }

    private StripeRefundResult parseRefund(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        Long amount = node.hasNonNull("amount") ? node.path("amount").asLong() : null;
        return new StripeRefundResult(
            textOrNull(node, "id"),
            textOrNull(node, "status"),
            amount,
            textOrNull(node, "failure_reason"),
            node.toString()
        );
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isTextual() ? v.asText() : null;
    }

    private String requireSecretKey(PaymentAppConfig config) {
        if (config == null || !StringUtils.hasText(config.getStripeSecretKey())) {
            throw new BizException("Stripe 渠道未配置 Secret Key，请先在管理后台「支付配置」中填写");
        }
        return config.getStripeSecretKey().trim();
    }

    private String resolveApiBase(PaymentAppConfig config) {
        String base = (config != null && StringUtils.hasText(config.getStripeApiBaseUrl()))
            ? config.getStripeApiBaseUrl().trim()
            : DEFAULT_API_BASE;
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String encodeForm(Map<String, String> form) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
        }
        return sb.toString();
    }

    private String urlEncode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }
}
