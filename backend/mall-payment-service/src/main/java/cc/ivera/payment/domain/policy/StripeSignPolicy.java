package cc.ivera.payment.domain.policy;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Stripe Webhook 签名校验纯领域策略：
 * 按 Stripe 官方规范校验 {@code Stripe-Signature: t=<unix_sec>,v1=<hex_hmac_sha256>}，
 * 校验时间戳防重放并使用常量时间比较防时序攻击。
 */
public final class StripeSignPolicy {

    public static final long DEFAULT_TOLERANCE_SECONDS = 300L;
    private static final String HMAC_SHA256 = "HmacSHA256";

    private StripeSignPolicy() {
    }

    /**
     * 校验 Stripe Webhook 签名。
     *
     * @param payload          原始请求体（原样 UTF-8 字符串，不可经 JSON 反序列化再拼装）
     * @param sigHeader        HTTP 请求头 {@code Stripe-Signature}
     * @param webhookSecret    Webhook 签名密钥（{@code whsec_...}）
     * @param nowEpochSeconds  当前 Unix 秒时间戳
     * @param toleranceSeconds 允许的时间偏差（秒），<= 0 时不校验时间窗
     * @return true=验签通过；false=签名无效、过期或参数缺失
     */
    public static boolean verifyWebhookSignature(String payload,
                                                 String sigHeader,
                                                 String webhookSecret,
                                                 long nowEpochSeconds,
                                                 long toleranceSeconds) {
        if (payload == null || sigHeader == null || sigHeader.isBlank()
            || webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        Long timestamp = null;
        List<String> v1Signatures = new ArrayList<>();
        for (String part : sigHeader.split(",")) {
            String trimmed = part.trim();
            int idx = trimmed.indexOf('=');
            if (idx <= 0 || idx >= trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, idx).trim();
            String val = trimmed.substring(idx + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(val);
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if ("v1".equals(key)) {
                v1Signatures.add(val);
            }
        }
        if (timestamp == null || v1Signatures.isEmpty()) {
            return false;
        }
        if (toleranceSeconds > 0L && Math.abs(nowEpochSeconds - timestamp) > toleranceSeconds) {
            return false;
        }

        String expectedHex = computeSignature(timestamp, payload, webhookSecret);
        byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);
        for (String candidate : v1Signatures) {
            if (MessageDigest.isEqual(expectedBytes, candidate.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 计算 {@code HMAC-SHA256(webhookSecret, timestamp + "." + payload)} 的小写十六进制摘要。
     */
    public static String computeSignature(long timestamp, String payload, String webhookSecret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            String signedPayload = timestamp + "." + (payload == null ? "" : payload);
            byte[] raw = mac.doFinal(signedPayload.getBytes(StandardCharsets.UTF_8));
            return toLowerHex(raw);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 算法不可用", e);
        }
    }

    /**
     * 从 Stripe Checkout URL 中提取 Session ID（{@code cs_...}），未匹配返回 null。
     */
    public static String extractSessionIdFromUrl(String checkoutUrl) {
        if (checkoutUrl == null || checkoutUrl.isBlank()) {
            return null;
        }
        int idx = checkoutUrl.indexOf("cs_");
        if (idx < 0) {
            return null;
        }
        int end = idx;
        while (end < checkoutUrl.length()) {
            char c = checkoutUrl.charAt(end);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_') {
                end++;
            } else {
                break;
            }
        }
        return end > idx + 3 ? checkoutUrl.substring(idx, end) : null;
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }
}
