package cc.ivera.bill.application;

import cc.ivera.bill.domain.gateway.ReconcileAlertGateway;
import cc.ivera.bill.domain.model.BillImport;
import cc.ivera.bill.domain.model.BillReconcileSummary;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MultiChannelAutoReconcileServiceTest {

    @Mock
    private BillReconcileService billReconcileService;
    @Mock
    private ReconcileAlertGateway reconcileAlertGateway;
    @Mock
    private DistributedLockTemplate lockTemplate;

    private MultiChannelAutoReconcileService service;

    @BeforeEach
    void setUp() {
        lenient().when(lockTemplate.execute(anyString(), anyLong(), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        service = new MultiChannelAutoReconcileService(
            billReconcileService, reconcileAlertGateway, lockTemplate, "STRIPE,PAYPAL,APPLE_PAY");
    }

    @Test
    void runForDateIsolatesSingleChannelFailureAndAlertsOnlyUnbalanced() {
        BillImport stripeImport = new BillImport();
        stripeImport.setImportNo("IMP-STRIPE-1");
        stripeImport.setStatus("RECONCILED");

        BillReconcileSummary stripeSummary = new BillReconcileSummary();
        stripeSummary.setImportNo("IMP-STRIPE-1");
        stripeSummary.setBalanced(true);
        stripeSummary.setOpenDiscrepancyCount(0);

        BillImport appleImport = new BillImport();
        appleImport.setImportNo("IMP-APPLE-1");
        appleImport.setStatus("RECONCILED");

        BillReconcileSummary appleSummary = new BillReconcileSummary();
        appleSummary.setImportNo("IMP-APPLE-1");
        appleSummary.setBalanced(false);
        appleSummary.setOpenDiscrepancyCount(2);

        when(billReconcileService.pullAndReconcile("STRIPE", "2026-12-03")).thenReturn(stripeImport);
        when(billReconcileService.getSummary("IMP-STRIPE-1")).thenReturn(stripeSummary);
        when(billReconcileService.pullAndReconcile("PAYPAL", "2026-12-03"))
            .thenThrow(new RuntimeException("PayPal API timeout"));
        when(billReconcileService.pullAndReconcile("APPLE_PAY", "2026-12-03")).thenReturn(appleImport);
        when(billReconcileService.getSummary("IMP-APPLE-1")).thenReturn(appleSummary);

        List<Map<String, Object>> results = service.runForDate("2026-12-03");

        assertEquals(3, results.size());
        assertEquals("STRIPE", results.get(0).get("channelCode"));
        assertTrue((Boolean) results.get(0).get("balanced"));

        assertEquals("PAYPAL", results.get(1).get("channelCode"));
        assertEquals("FAILED", results.get(1).get("status"));

        assertEquals("APPLE_PAY", results.get(2).get("channelCode"));
        assertFalse((Boolean) results.get(2).get("balanced"));
        assertEquals(2L, results.get(2).get("openDiscrepancyCount"));

        verify(reconcileAlertGateway, never()).notifyUnbalanced(stripeSummary);
        verify(reconcileAlertGateway).notifyUnbalanced(appleSummary);
    }
}
