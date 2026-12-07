package cc.ivera.payment.domain.policy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * YunGouOS MD5 签名与验签纯领域策略（零框架依赖）。
 */
public final class YunGouOsSignPolicy {

    private static final String[] PAY_NOTIFY_SIGN_KEYS = {
        "code", "orderNo", "outTradeNo", "payNo", "money", "mchId"
    };

    private YunGouOsSignPolicy() {
    }

    /**
     * 按 YunGouOS 规则计算签名：过滤空值与 sign 字段，按键名 ASCII 升序拼接 k=v&...&key=xxx 后做 MD5 大写。
     */
    public static String sign(Map<String, String> params, String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("YunGouOS 商户密钥不能为空");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        if (params != null) {
            for (Map.Entry<String, String> entry : params.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null || "sign".equals(k) || v == null || v.isBlank()) {
                    continue;
                }
                sorted.put(k, v);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append('&');
        }
        sb.append("key=").append(key.trim());
        return md5UpperHex(sb.toString());
    }

    /**
     * 通用验签（常量时间比对，防时序攻击）。
     */
    public static boolean verify(Map<String, String> params, String expectedSign, String key) {
        if (expectedSign == null || expectedSign.isBlank() || key == null || key.isBlank()) {
            return false;
        }
        String actual = sign(params, key);
        byte[] actualBytes = actual.getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = expectedSign.trim().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(actualBytes, expectedBytes);
    }

    /**
     * YunGouOS 支付异步回调验签：仅对官方约定的固定参与签名字段进行校验。
     */
    public static boolean verifyPayNotify(Map<String, String> params, String key) {
        if (params == null) {
            return false;
        }
        String sign = params.get("sign");
        Map<String, String> signParams = new LinkedHashMap<>();
        for (String field : PAY_NOTIFY_SIGN_KEYS) {
            String value = params.get(field);
            if (value != null && !value.isBlank()) {
                signParams.put(field, value);
            }
        }
        return verify(signParams, sign, key);
    }

    private static String md5UpperHex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString().toUpperCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 MD5 算法支持", e);
        }
    }
}
