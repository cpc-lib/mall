package cc.ivera.order.application;

import cc.ivera.order.domain.repository.SalesDailyStatRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Date;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesDailyStatRefreshServiceTest {

    @Mock
    private SalesDailyStatRepository repository;
    @Mock
    private DistributedLockTemplate lockTemplate;

    private SalesDailyStatRefreshService service;

    @BeforeEach
    void setUp() {
        lenient().when(lockTemplate.execute(anyString(), anyLong(), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        service = new SalesDailyStatRefreshService(repository, lockTemplate);
    }

    @Test
    void refreshForDateUpsertsBothDailyTablesUnderLock() {
        when(repository.upsertDailySalesStat(eq("2026-12-03"), any(Date.class), any(Date.class))).thenReturn(2);
        when(repository.upsertDailyProductSalesStat(eq("2026-12-03"), any(Date.class), any(Date.class))).thenReturn(5);

        Map<String, Object> result = service.refreshForDate("2026-12-03");

        assertEquals("2026-12-03", result.get("statDate"));
        assertEquals(2, result.get("salesRows"));
        assertEquals(5, result.get("productRows"));
        verify(repository).upsertDailySalesStat(eq("2026-12-03"), any(Date.class), any(Date.class));
        verify(repository).upsertDailyProductSalesStat(eq("2026-12-03"), any(Date.class), any(Date.class));
    }

    @Test
    void refreshForDateRejectsInvalidFormat() {
        assertThrows(BizException.class, () -> service.refreshForDate("2026/12/03"));
    }
}
