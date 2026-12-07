package cc.ivera.order.infrastructure.cache;

import cc.ivera.order.domain.gateway.SeckillQuotaGate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 基于 Redis Lua 脚本的秒杀原子预扣门闩：
 * 单次原子执行「库存存在性校验 → 每人限购校验 → 扣减库存 + 递增用户已购计数」，
 * 将 99% 无效高并发抢购流量拦截在内存层，保护 DM8 与下游商品服务。
 */
@Component
@Slf4j
public class RedisSeckillQuotaGate implements SeckillQuotaGate {

    private static final String STOCK_KEY_PREFIX = "seckill:stock:";
    private static final String BOUGHT_KEY_PREFIX = "seckill:bought:";
    private static final Duration DEFAULT_TTL = Duration.ofDays(7);

    /**
     * KEYS[1] = seckill:stock:{activityId}
     * KEYS[2] = seckill:bought:{activityId}
     * ARGV[1] = userId
     * ARGV[2] = qty
     * ARGV[3] = perUserLimit
     * 返回：1=成功；-1=未预热；-2=库存不足；-3=超每人限购
     */
    private static final DefaultRedisScript<Long> PRE_DEDUCT_SCRIPT = new DefaultRedisScript<>(
        "local stock = redis.call('GET', KEYS[1]) " +
        "if not stock then return -1 end " +
        "local qty = tonumber(ARGV[2]) " +
        "local limit = tonumber(ARGV[3]) " +
        "local bought = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0') " +
        "if limit > 0 and (bought + qty) > limit then return -3 end " +
        "if tonumber(stock) < qty then return -2 end " +
        "redis.call('DECRBY', KEYS[1], qty) " +
        "redis.call('HINCRBY', KEYS[2], ARGV[1], qty) " +
        "return 1",
        Long.class
    );

    /**
     * 原子回滚：归还库存并回退用户已购计数（下限 0）。
     */
    private static final DefaultRedisScript<Long> ROLLBACK_SCRIPT = new DefaultRedisScript<>(
        "local stock = redis.call('GET', KEYS[1]) " +
        "if stock then redis.call('INCRBY', KEYS[1], tonumber(ARGV[2])) end " +
        "local bought = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0') " +
        "local nextBought = bought - tonumber(ARGV[2]) " +
        "if nextBought <= 0 then redis.call('HDEL', KEYS[2], ARGV[1]) " +
        "else redis.call('HSET', KEYS[2], ARGV[1], tostring(nextBought)) end " +
        "return 1",
        Long.class
    );

    private final StringRedisTemplate redisTemplate;

    public RedisSeckillQuotaGate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void warmUpStock(Long activityId, int availableStock) {
        if (activityId == null) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(stockKey(activityId), String.valueOf(Math.max(0, availableStock)), DEFAULT_TTL);
            redisTemplate.expire(boughtKey(activityId), DEFAULT_TTL);
        } catch (Exception e) {
            log.warn("秒杀库存预热 Redis 失败（降级走 DB CAS），activityId={}, err={}", activityId, e.getMessage());
        }
    }

    @Override
    public PreDeductResult tryPreDeduct(Long activityId, Long userId, int qty, int perUserLimit) {
        if (activityId == null || userId == null || qty <= 0) {
            return PreDeductResult.UNAVAILABLE;
        }
        try {
            Long code = redisTemplate.execute(
                PRE_DEDUCT_SCRIPT,
                List.of(stockKey(activityId), boughtKey(activityId)),
                String.valueOf(userId),
                String.valueOf(qty),
                String.valueOf(perUserLimit)
            );
            if (code == null) {
                return PreDeductResult.UNAVAILABLE;
            }
            return switch (code.intValue()) {
                case 1 -> PreDeductResult.OK;
                case -1 -> PreDeductResult.NOT_WARMED_UP;
                case -2 -> PreDeductResult.OUT_OF_STOCK;
                case -3 -> PreDeductResult.OVER_LIMIT;
                default -> PreDeductResult.UNAVAILABLE;
            };
        } catch (Exception e) {
            log.warn("秒杀 Redis Lua 预扣异常（降级走 DB 锁与 CAS），activityId={}, err={}", activityId, e.getMessage());
            return PreDeductResult.UNAVAILABLE;
        }
    }

    @Override
    public void rollbackQuota(Long activityId, Long userId, int qty) {
        if (activityId == null || userId == null || qty <= 0) {
            return;
        }
        try {
            redisTemplate.execute(
                ROLLBACK_SCRIPT,
                List.of(stockKey(activityId), boughtKey(activityId)),
                String.valueOf(userId),
                String.valueOf(qty)
            );
        } catch (Exception e) {
            log.warn("秒杀 Redis 配额回滚异常，activityId={}, userId={}, err={}", activityId, userId, e.getMessage());
        }
    }

    private String stockKey(Long activityId) {
        return STOCK_KEY_PREFIX + activityId;
    }

    private String boughtKey(Long activityId) {
        return BOUGHT_KEY_PREFIX + activityId;
    }
}
