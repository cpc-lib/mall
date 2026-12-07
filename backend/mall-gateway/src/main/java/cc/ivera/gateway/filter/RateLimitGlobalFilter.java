package cc.ivera.gateway.filter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 网关热点营销写接口限流过滤器：
 * 对 {@code POST /api/seckill/.../order} 与 {@code POST /api/coupons/.../claim}
 * 执行按客户端 IP + 路径的每秒固定窗口限流，防止恶意刷单与瞬时突发流量打穿后端。
 */
@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {

    private static final int MAX_BUCKETS = 10_000;
    private static final byte[] TOO_MANY_BODY =
        "{\"code\":429,\"message\":\"请求过于频繁，请稍后重试\"}".getBytes(StandardCharsets.UTF_8);

    private final boolean enabled;
    private final int maxRequestsPerSecond;
    private final ConcurrentHashMap<String, WindowCounter> buckets = new ConcurrentHashMap<>();

    public RateLimitGlobalFilter(
        @Value("${mall.rate-limit.enabled:true}") boolean enabled,
        @Value("${mall.rate-limit.max-requests-per-second:10}") int maxRequestsPerSecond) {
        this.enabled = enabled;
        this.maxRequestsPerSecond = Math.max(1, maxRequestsPerSecond);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!enabled) {
            return chain.filter(exchange);
        }
        HttpMethod method = exchange.getRequest().getMethod();
        String path = exchange.getRequest().getURI().getPath();
        if (method != HttpMethod.POST || !isRateLimitedPath(path)) {
            return chain.filter(exchange);
        }

        String clientKey = resolveClientIp(exchange) + ":" + path;
        if (!tryAcquire(clientKey, System.currentTimeMillis() / 1000L)) {
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
            DataBuffer buf = exchange.getResponse().bufferFactory().wrap(TOO_MANY_BODY);
            return exchange.getResponse().writeWith(Mono.just(buf));
        }
        return chain.filter(exchange);
    }

    boolean isRateLimitedPath(String path) {
        if (path == null) {
            return false;
        }
        return (path.startsWith("/api/seckill/") && path.endsWith("/order"))
            || (path.startsWith("/api/coupons/") && path.endsWith("/claim"));
    }

    boolean tryAcquire(String key, long currentSecond) {
        if (buckets.size() > MAX_BUCKETS) {
            buckets.clear();
        }
        WindowCounter counter = buckets.compute(key, (k, existing) -> {
            if (existing == null || existing.second != currentSecond) {
                return new WindowCounter(currentSecond);
            }
            return existing;
        });
        return counter.count.incrementAndGet() <= maxRequestsPerSecond;
    }

    private String resolveClientIp(ServerWebExchange exchange) {
        String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        if (exchange.getRequest().getRemoteAddress() != null
            && exchange.getRequest().getRemoteAddress().getAddress() != null) {
            return exchange.getRequest().getRemoteAddress().getAddress().getHostAddress();
        }
        return "unknown";
    }

    @Override
    public int getOrder() {
        return -100;
    }

    private static final class WindowCounter {
        final long second;
        final AtomicInteger count = new AtomicInteger(0);

        WindowCounter(long second) {
            this.second = second;
        }
    }
}
