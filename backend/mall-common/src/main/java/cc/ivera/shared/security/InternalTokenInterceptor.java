package cc.ivera.shared.security;

import cc.ivera.shared.domain.exception.ErrorCode;
import cc.ivera.shared.web.R;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

/**
 * 内部服务契约 {@code /internal/**} 的 HMAC-SHA256 签名与令牌校验。
 * <p>
 * 开启（配置 {@code internal.auth.token} / {@code INTERNAL_AUTH_TOKEN}）后：
 * <ol>
 *   <li>优先校验 {@code X-Internal-Service} + {@code X-Internal-Timestamp}（±60s 防重放）+ {@code X-Internal-Sign}（HMAC-SHA256）；</li>
 *   <li>未传签名头时，若允许兼容旧静态令牌（{@code requireSignature=false}）则校验 {@link #HEADER} 常量时间相等；</li>
 *   <li>未配置密钥时保持本地直连开发可用。</li>
 * </ol>
 */
public class InternalTokenInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Token";

    private final String secret;
    private final byte[] expected;
    private final boolean requireSignature;
    private final ObjectMapper objectMapper;

    public InternalTokenInterceptor(String token, ObjectMapper objectMapper) {
        this(token, false, objectMapper);
    }

    public InternalTokenInterceptor(String token, boolean requireSignature, ObjectMapper objectMapper) {
        this.secret = StringUtils.hasText(token) ? token : null;
        this.expected = this.secret != null ? this.secret.getBytes(StandardCharsets.UTF_8) : null;
        this.requireSignature = requireSignature;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
        throws Exception {
        if (expected == null) {
            return true;
        }
        String sig = request.getHeader(InternalAuthSigner.HEADER_SIGNATURE);
        if (StringUtils.hasText(sig)) {
            String service = request.getHeader(InternalAuthSigner.HEADER_SERVICE);
            String ts = request.getHeader(InternalAuthSigner.HEADER_TIMESTAMP);
            boolean ok = InternalAuthSigner.verify(
                secret, service, ts, sig, request.getMethod(), request.getRequestURI(),
                Instant.now().getEpochSecond(), InternalAuthSigner.DEFAULT_TOLERANCE_SECONDS
            );
            if (ok) {
                return true;
            }
            return reject(response, "内部调用签名无效或已过期");
        }
        if (!requireSignature) {
            String actual = request.getHeader(HEADER);
            if (actual != null && MessageDigest.isEqual(expected, actual.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return reject(response, "内部调用令牌或签名缺失");
    }

    private boolean reject(HttpServletResponse response, String msg) throws Exception {
        response.setStatus(ErrorCode.FORBIDDEN.getCode());
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(R.error(ErrorCode.FORBIDDEN, msg)));
        return false;
    }
}
