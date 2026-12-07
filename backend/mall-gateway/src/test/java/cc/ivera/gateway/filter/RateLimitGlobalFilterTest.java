package cc.ivera.gateway.filter;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitGlobalFilterTest {

    @Test
    void enforcesPerSecondQuotaAndResetsNextSecond() {
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(true, 2);

        assertTrue(filter.isRateLimitedPath("/api/seckill/1/order"));
        assertTrue(filter.isRateLimitedPath("/api/coupons/5/claim"));
        assertFalse(filter.isRateLimitedPath("/api/product/list"));

        assertTrue(filter.tryAcquire("127.0.0.1:/api/seckill/1/order", 1000L));
        assertTrue(filter.tryAcquire("127.0.0.1:/api/seckill/1/order", 1000L));
        assertFalse(filter.tryAcquire("127.0.0.1:/api/seckill/1/order", 1000L));
        // 下一秒窗口重置
        assertTrue(filter.tryAcquire("127.0.0.1:/api/seckill/1/order", 1001L));
    }
}
