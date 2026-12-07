package cc.ivera.order.domain.policy;

import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SeckillPolicyTest {

    @Test
    void checkActivityWindowEnforcesEnabledAndTimeRange() {
        Date now = new Date(1_700_000_000_000L);
        Date before = new Date(now.getTime() - 60_000L);
        Date after = new Date(now.getTime() + 60_000L);

        assertNull(SeckillPolicy.checkActivityWindow("ENABLED", before, after, now));
        assertNotNull(SeckillPolicy.checkActivityWindow("DISABLED", before, after, now));
        assertNotNull(SeckillPolicy.checkActivityWindow("ENABLED", after, new Date(after.getTime() + 60_000L), now));
        assertNotNull(SeckillPolicy.checkActivityWindow("ENABLED", new Date(before.getTime() - 60_000L), before, now));
    }

    @Test
    void checkPurchaseQuotaEnforcesPerUserLimitAndStock() {
        assertNull(SeckillPolicy.checkPurchaseQuota(0, 1, 2, 10));
        assertNotNull(SeckillPolicy.checkPurchaseQuota(2, 1, 2, 10));
        assertNotNull(SeckillPolicy.checkPurchaseQuota(0, 5, 10, 3));
        assertEquals(1980, SeckillPolicy.calculateSeckillPayAmount(990, 2));
    }
}
