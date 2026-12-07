package cc.ivera.shared.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;

/**
 * 内部服务调用 HMAC-SHA256 签名与防重放校验器：
 * 签名原文为 {@code service + "\n" + timestamp + "\n" + method + "\n" + path}，
 * 使用常量时间比较防时序攻击，默认校验 ±60 秒防重放时间窗。
 */
public final class InternalAuthSigner {

    public static final String HEADER_SERVICE = "X-Internal-Service";
    public static final String HEADER_TIMESTAMP = "X-Internal-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Internal-Sign";
    public static final long DEFAULT_TOLERANCE_SECONDS = 60L;

    private static final String HMAC_SHA256 = "HmacSHA256";

    private InternalAuthSigner() {
    }

    public static String sign(String secret, String service, long timestampSec, String method, String path) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("内部认证密钥不能为空");
        }
        String canonical = (service == null ? "" : service.trim())
            + "\n" + timestampSec
            + "\n" + (method == null ? "" : method.trim().toUpperCase())
            + "\n" + normalizePath(path);
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            return toLowerHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    public static boolean verify(String secret,
                                 String service,
                                 String timestampHeader,
                                 String signatureHeader,
                                 String method,
                                 String path,
                                 long nowEpochSec,
                                 long toleranceSec) {
        if (secret == null || secret.isBlank()
            || service == null || service.isBlank()
            || timestampHeader == null || timestampHeader.isBlank()
            || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (toleranceSec > 0L && Math.abs(nowEpochSec - ts) > toleranceSec) {
            return false;
        }
        String expected = sign(secret, service, ts, method, path);
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            signatureHeader.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "/";
        }
        int q = path.indexOf('?');
        String clean = q >= 0 ? path.substring(0, q) : path;
        return clean.startsWith("/") ? clean : ("/" + clean);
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
