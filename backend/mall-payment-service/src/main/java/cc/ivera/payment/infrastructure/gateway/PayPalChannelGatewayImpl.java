package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.payment.domain.gateway.PayPalChannelGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.shared.domain.exception.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PayPal REST API v2 独立 HTTP 客户端适配器（OAuth2 Client Credentials + Orders v2 + Payments v2 + Webhooks v1）。
 */
@Component
@Slf4j
public class PayPalChannelGatewayImpl implements PayPalChannelGateway {

    private static final String DEFAULT_API_BASE = "https://api-m.sandbox.paypal.com";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    public PayPalChannelGatewayImpl(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    }

    @Override
    public PayPalOrderResult createOrder(PaymentAppConfig config,
                                         String paymentNo,
                                         String orderNo,
                                         String amountValue,
                                         String currency,
                                         String description,
                                         String returnUrl,
                                         String cancelUrl) {
        Map<String, Object> amount = Map.of(
            "currency_code", currency,
            "value", amountValue
        );
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("reference_id", paymentNo);
        unit.put("custom_id", orderNo);
        unit.put("description", description);
        unit.put("amount", amount);

        Map<String, Object> appCtx = Map.of(
            "return_url", returnUrl,
            "cancel_url", cancelUrl,
            "user_action", "PAY_NOW"
        );
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("intent", "CAPTURE");
        body.put("purchase_units", List.of(unit));
        body.put("application_context", appCtx);

        JsonNode json = postJson(config, "/v2/checkout/orders", body, paymentNo);
        return parseOrder(json);
    }

    @Override
    public PayPalOrderResult getOrder(PaymentAppConfig config, String paypalOrderId) {
        JsonNode json = getJson(config, "/v2/checkout/orders/" + urlEncode(paypalOrderId));
        return parseOrder(json);
    }

    @Override
    public PayPalOrderResult captureOrder(PaymentAppConfig config, String paypalOrderId) {
        JsonNode json = postJson(config, "/v2/checkout/orders/" + urlEncode(paypalOrderId) + "/capture",
            Map.of(), "capture-" + paypalOrderId);
        return parseOrder(json);
    }

    @Override
    public boolean verifyWebhookSignature(PaymentAppConfig config, Map<String, String> headers, String rawBody) {
        if (config == null || !StringUtils.hasText(config.getPaypalWebhookId())) {
            log.warn("PayPal 未配置 webhook_id，拒绝回调");
            return false;
        }
        try {
            Map<String, Object> verifyReq = new LinkedHashMap<>();
            verifyReq.put("auth_algo", headerIgnoreCase(headers, "PAYPAL-AUTH-ALGO"));
            verifyReq.put("cert_url", headerIgnoreCase(headers, "PAYPAL-CERT-URL"));
            verifyReq.put("transmission_id", headerIgnoreCase(headers, "PAYPAL-TRANSMISSION-ID"));
            verifyReq.put("transmission_sig", headerIgnoreCase(headers, "PAYPAL-TRANSMISSION-SIG"));
            verifyReq.put("transmission_time", headerIgnoreCase(headers, "PAYPAL-TRANSMISSION-TIME"));
            verifyReq.put("webhook_id", config.getPaypalWebhookId().trim());
            verifyReq.put("webhook_event", objectMapper.readTree(rawBody));

            JsonNode res = postJson(config, "/v1/notifications/verify-webhook-signature", verifyReq, null);
            return "SUCCESS".equalsIgnoreCase(res.path("verification_status").asText(""));
        } catch (Exception e) {
            log.warn("PayPal Webhook 验签异常：{}", e.getMessage());
            return false;
        }
    }

    @Override
    public PayPalRefundResult refundCapture(PaymentAppConfig config,
                                            String captureId,
                                            String refundNo,
                                            String amountValue,
                                            String currency,
                                            String note) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", Map.of("currency_code", currency, "value", amountValue));
        body.put("invoice_id", refundNo);
        if (StringUtils.hasText(note)) {
            body.put("note_to_payer", note.length() > 200 ? note.substring(0, 200) : note);
        }
        JsonNode json = postJson(config, "/v2/payments/captures/" + urlEncode(captureId) + "/refund", body, refundNo);
        return parseRefund(json);
    }

    @Override
    public PayPalRefundResult getRefund(PaymentAppConfig config, String paypalRefundId) {
        JsonNode json = getJson(config, "/v2/payments/refunds/" + urlEncode(paypalRefundId));
        return parseRefund(json);
    }

    @Override
    public java.util.List<PayPalTransactionItem> listTransactionsByTimeRange(PaymentAppConfig config,
                                                                             String startIso,
                                                                             String endIso) {
        String path = "/v1/reporting/transactions?start_date=" + urlEncode(startIso)
            + "&end_date=" + urlEncode(endIso) + "&fields=all&page_size=500";
        JsonNode root = getJson(config, path);
        JsonNode details = root.path("transaction_details");
        java.util.List<PayPalTransactionItem> result = new java.util.ArrayList<>();
        if (!details.isArray()) {
            return result;
        }
        for (JsonNode entry : details) {
            JsonNode info = entry.path("transaction_info");
            result.add(new PayPalTransactionItem(
                info.path("transaction_id").asText(null),
                info.path("paypal_reference_id").asText(null),
                info.path("custom_field").asText(null),
                info.path("invoice_id").asText(null),
                info.path("transaction_event_code").asText(null),
                info.path("transaction_status").asText(null),
                info.path("transaction_amount").path("value").asText(null),
                info.path("fee_amount").path("value").asText(null),
                info.path("transaction_updated_date").asText(null),
                entry.toString()
            ));
        }
        return result;
    }

    private String getAccessToken(PaymentAppConfig config) {
        if (config == null || !StringUtils.hasText(config.getPaypalClientId())
            || !StringUtils.hasText(config.getPaypalClientSecret())) {
            throw new BizException("PayPal 渠道未配置 Client ID 或 Client Secret，请先在管理后台「支付配置」中填写");
        }
        String cacheKey = resolveApiBase(config) + "|" + config.getPaypalClientId().trim();
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(Instant.now().plusSeconds(60))) {
            return cached.accessToken();
        }

        String basic = Base64.getEncoder().encodeToString(
            (config.getPaypalClientId().trim() + ":" + config.getPaypalClientSecret().trim())
                .getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(resolveApiBase(config) + "/v1/oauth2/token"))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Basic " + basic)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials", StandardCharsets.UTF_8))
            .build();
        JsonNode json = send(req, "/v1/oauth2/token");
        String accessToken = json.path("access_token").asText("");
        long expiresIn = json.path("expires_in").asLong(300L);
        if (!StringUtils.hasText(accessToken)) {
            throw new BizException("PayPal OAuth2 未返回 access_token");
        }
        tokenCache.put(cacheKey, new CachedToken(accessToken, Instant.now().plusSeconds(expiresIn)));
        return accessToken;
    }

    private JsonNode postJson(PaymentAppConfig config, String path, Object payload, String requestId) {
        try {
            String token = getAccessToken(config);
            String jsonBody = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(resolveApiBase(config) + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
            if (StringUtils.hasText(requestId)) {
                builder.header("PayPal-Request-Id", requestId);
            }
            return send(builder.build(), path);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("PayPal 请求构造异常：" + e.getMessage());
        }
    }

    private JsonNode getJson(PaymentAppConfig config, String path) {
        String token = getAccessToken(config);
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(resolveApiBase(config) + path))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
        return send(req, path);
    }

    private JsonNode send(HttpRequest req, String path) {
        try {
            HttpResponse<String> response = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String raw = response.body();
            JsonNode json = StringUtils.hasText(raw) ? objectMapper.readTree(raw) : objectMapper.createObjectNode();
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String msg = json.path("message").asText(raw);
                log.warn("PayPal API 调用失败，path={}, status={}, msg={}", path, response.statusCode(), msg);
                throw new BizException("PayPal 支付渠道调用失败：" + msg);
            }
            return json;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("PayPal API 网络异常，path={}", path, e);
            throw new BizException("PayPal 支付渠道通信异常：" + e.getMessage());
        }
    }

    private PayPalOrderResult parseOrder(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        String approveUrl = null;
        JsonNode links = node.path("links");
        if (links.isArray()) {
            for (JsonNode link : links) {
                String rel = link.path("rel").asText("");
                if ("approve".equalsIgnoreCase(rel) || "payer-action".equalsIgnoreCase(rel)) {
                    approveUrl = link.path("href").asText(null);
                    break;
                }
            }
        }
        String referenceId = null;
        String captureId = null;
        String captureAmount = null;
        JsonNode units = node.path("purchase_units");
        if (units.isArray() && !units.isEmpty()) {
            JsonNode u = units.get(0);
            referenceId = u.path("reference_id").asText(null);
            JsonNode captures = u.path("payments").path("captures");
            if (captures.isArray() && !captures.isEmpty()) {
                JsonNode cap = captures.get(0);
                captureId = cap.path("id").asText(null);
                captureAmount = cap.path("amount").path("value").asText(null);
            }
        }
        return new PayPalOrderResult(
            node.path("id").asText(null),
            node.path("status").asText(null),
            approveUrl,
            captureId,
            captureAmount,
            referenceId,
            node.toString()
        );
    }

    private PayPalRefundResult parseRefund(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        return new PayPalRefundResult(
            node.path("id").asText(null),
            node.path("status").asText(null),
            node.path("amount").path("value").asText(null),
            node.toString()
        );
    }

    private String headerIgnoreCase(Map<String, String> headers, String key) {
        if (headers == null) {
            return "";
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (key.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue() == null ? "" : entry.getValue();
            }
        }
        return "";
    }

    private String resolveApiBase(PaymentAppConfig config) {
        String base = (config != null && StringUtils.hasText(config.getPaypalApiBaseUrl()))
            ? config.getPaypalApiBaseUrl().trim()
            : DEFAULT_API_BASE;
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String urlEncode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }

    private record CachedToken(String accessToken, Instant expiresAt) {
    }
}
