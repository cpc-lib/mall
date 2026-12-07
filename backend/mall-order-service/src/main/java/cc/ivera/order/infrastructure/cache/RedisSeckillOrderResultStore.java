package cc.ivera.order.infrastructure.cache;

import cc.ivera.order.domain.gateway.SeckillOrderResultStore;
import cc.ivera.order.domain.model.SeckillOrderResult;
import cc.ivera.shared.infrastructure.util.JsonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * 秒杀异步下单结果 Redis 存储：key 为 seckill:order:result:{requestId}，TTL 取订单超时 + 10 分钟缓冲。
 */
@Component
public class RedisSeckillOrderResultStore implements SeckillOrderResultStore {

    private static final String KEY_PREFIX = "seckill:order:result:";
    private static final long RESULT_TTL_BUFFER_MINUTES = 10L;

    private final StringRedisTemplate redisTemplate;

    @Value("${payment.order.expire-minutes:3}")
    private long orderExpireMinutes = 3L;

    public RedisSeckillOrderResultStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void markQueued(String requestId, Long userId) {
        save(result(requestId, userId, SeckillOrderResult.STATUS_QUEUED, null, null));
    }

    @Override
    public void markSuccess(String requestId, Long userId, String orderNo) {
        save(result(requestId, userId, SeckillOrderResult.STATUS_SUCCESS, orderNo, null));
    }

    @Override
    public void markFailed(String requestId, Long userId, String reason) {
        save(result(requestId, userId, SeckillOrderResult.STATUS_FAILED, null, reason));
    }

    @Override
    public SeckillOrderResult get(String requestId) {
        if (!StringUtils.hasText(requestId)) {
            return null;
        }
        String json = redisTemplate.opsForValue().get(KEY_PREFIX + requestId);
        return StringUtils.hasText(json) ? JsonUtils.toObject(json, SeckillOrderResult.class) : null;
    }

    private void save(SeckillOrderResult result) {
        redisTemplate.opsForValue().set(
            KEY_PREFIX + result.getRequestId(),
            JsonUtils.toJson(result),
            Duration.ofMinutes(orderExpireMinutes + RESULT_TTL_BUFFER_MINUTES)
        );
    }

    private SeckillOrderResult result(String requestId, Long userId, String status, String orderNo, String reason) {
        SeckillOrderResult result = new SeckillOrderResult();
        result.setRequestId(requestId);
        result.setUserId(userId);
        result.setStatus(status);
        result.setOrderNo(orderNo);
        result.setReason(reason);
        return result;
    }
}
