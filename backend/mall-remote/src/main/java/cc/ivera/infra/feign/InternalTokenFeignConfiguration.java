package cc.ivera.infra.feign;

import cc.ivera.shared.security.InternalAuthSigner;
import cc.ivera.shared.security.InternalTokenInterceptor;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.time.Instant;

/**
 * 内部调用签名与令牌透传：所有 Feign 客户端在配置了 {@code internal.auth.token}
 * （环境变量 {@code INTERNAL_AUTH_TOKEN}）时，自动按请求方法与路径生成 HMAC-SHA256 签名
 * （{@code X-Internal-Service} / {@code X-Internal-Timestamp} / {@code X-Internal-Sign}），
 * 同时附加 {@code X-Internal-Token} 保持滚动升级兼容。
 */
@Configuration
@ConditionalOnClass(RequestInterceptor.class)
public class InternalTokenFeignConfiguration {

    @Bean
    public RequestInterceptor internalTokenPropagator(
        @Value("${internal.auth.token:}") String token,
        @Value("${spring.application.name:mall-service}") String appName) {
        return template -> {
            if (StringUtils.hasText(token)) {
                long nowSec = Instant.now().getEpochSecond();
                String sign = InternalAuthSigner.sign(token, appName, nowSec, template.method(), template.path());
                template.header(InternalAuthSigner.HEADER_SERVICE, appName);
                template.header(InternalAuthSigner.HEADER_TIMESTAMP, String.valueOf(nowSec));
                template.header(InternalAuthSigner.HEADER_SIGNATURE, sign);
                template.header(InternalTokenInterceptor.HEADER, token);
            }
        };
    }
}
