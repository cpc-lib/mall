package cc.ivera.payment.application.impl;

import cc.ivera.payment.application.AliPayService;
import cc.ivera.payment.application.dto.ChannelBillPullResultDTO;
import cc.ivera.payment.application.wxpay.WxPayBillFacade;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalTransactionItem;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripePaymentLedgerItem;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeRefundLedgerItem;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChannelBillPullServiceImplTest {

    @Mock
    private PaymentConfigGateway paymentConfigGateway;
    @Mock
    private StripeChannelGateway stripeChannelGateway;
    @Mock
    private PayPalChannelGateway payPalChannelGateway;
    @Mock
    private AliPayService aliPayService;
    @Mock
    private WxPayBillFacade wxPayBillFacade;

    private ChannelBillPullServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ChannelBillPullServiceImpl(
            paymentConfigGateway, stripeChannelGateway, payPalChannelGateway, aliPayService, wxPayBillFacade);
    }

    @Test
    void pullStripeAndApplePayNormalizesPaymentsAndRefunds() {
        PaymentAppConfig stripeCfg = new PaymentAppConfig();
        stripeCfg.setChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        stripeCfg.setStripeSecretKey("sk_test_123");

        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_APPLE_PAY)).thenReturn(null);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(stripeCfg);
        when(stripeChannelGateway.listPaymentIntentsByTimeRange(eq(stripeCfg), anyLong(), anyLong()))
            .thenReturn(List.of(
                new StripePaymentLedgerItem("pi_1", "ORD-1", "PAY-1", "apple_pay", "succeeded", 5000L, 1_764_806_400L, "{}"),
                new StripePaymentLedgerItem("pi_2", "ORD-2", "PAY-2", "google_pay", "succeeded", 3000L, 1_764_806_400L, "{}")
            ));
        when(stripeChannelGateway.listRefundsByTimeRange(eq(stripeCfg), anyLong(), anyLong()))
            .thenReturn(List.of(
                new StripeRefundLedgerItem("re_1", "pi_1", "apple_pay", "REF-1", "succeeded", 1000L, 1_764_806_500L, "{}")
            ));

        ChannelBillPullResultDTO result = service.pullChannelBill("APPLE_PAY", "2026-12-04");

        assertEquals("APPLE_PAY", result.getChannelCode());
        // 过滤掉 google_pay 支付，保留 apple_pay 支付 + 退款
        assertEquals(2, result.getRecords().size());
        assertEquals("PAY", result.getRecords().get(0).getRecordType());
        assertEquals(5000, result.getRecords().get(0).getTotalAmount());
        assertEquals("REFUND", result.getRecords().get(1).getRecordType());
        assertEquals(1000, result.getRecords().get(1).getRefundAmount());
    }

    @Test
    void pullStripeFamilyFiltersPaymentsAndRefundsByWalletType() {
        PaymentAppConfig stripeCfg = new PaymentAppConfig();
        stripeCfg.setChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        stripeCfg.setStripeSecretKey("sk_test_123");
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(anyString())).thenReturn(stripeCfg);

        when(stripeChannelGateway.listPaymentIntentsByTimeRange(eq(stripeCfg), anyLong(), anyLong()))
            .thenReturn(List.of(
                new StripePaymentLedgerItem("pi_apple", "OA", "PA", "apple_pay", "succeeded", 1000L, 100L, "{}"),
                new StripePaymentLedgerItem("pi_google", "OG", "PG", "google_pay", "succeeded", 2000L, 101L, "{}"),
                new StripePaymentLedgerItem("pi_card", "OC", "PC", null, "succeeded", 3000L, 102L, "{}")
            ));
        when(stripeChannelGateway.listRefundsByTimeRange(eq(stripeCfg), anyLong(), anyLong()))
            .thenReturn(List.of(
                new StripeRefundLedgerItem("re_apple", "pi_apple", "apple_pay", "RA", "succeeded", 100L, 200L, "{}"),
                new StripeRefundLedgerItem("re_google", "pi_google", "google_pay", "RG", "succeeded", 200L, 201L, "{}"),
                new StripeRefundLedgerItem("re_card", "pi_card", null, "RC", "succeeded", 300L, 202L, "{}")
            ));

        // GOOGLE_PAY：仅收 google_pay，apple_pay 与普通卡（walletType=null）均不混入
        assertEquals(2, service.pullChannelBill("GOOGLE_PAY", "2026-12-04").getRecords().size());
        // APPLE_PAY：仅收 apple_pay
        assertEquals(2, service.pullChannelBill("APPLE_PAY", "2026-12-04").getRecords().size());
        // STRIPE：收全部（3 笔支付 + 3 笔退款）
        assertEquals(6, service.pullChannelBill("STRIPE", "2026-12-04").getRecords().size());
    }

    @Test
    void pullPayPalSeparatesPaymentsRefundsAndFeeAudit() {
        PaymentAppConfig ppCfg = new PaymentAppConfig();
        ppCfg.setChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(ppCfg);
        when(payPalChannelGateway.listTransactionsByTimeRange(eq(ppCfg), anyString(), anyString()))
            .thenReturn(List.of(
                new PayPalTransactionItem("CAP-1", null, "ORD-PP-1", null, "T0006", "S", "19.90", "-0.88", "2026-12-04T02:00:00Z", "{}"),
                new PayPalTransactionItem("REF-PP-1", "CAP-1", "ORD-PP-1", "RF-1", "T1107", "S", "-5.00", "0.00", "2026-12-04T03:00:00Z", "{}")
            ));

        ChannelBillPullResultDTO result = service.pullChannelBill("PAYPAL", "2026-12-04");

        assertEquals(2, result.getRecords().size());
        assertEquals("PAY", result.getRecords().get(0).getRecordType());
        assertEquals(1990, result.getRecords().get(0).getTotalAmount());
        assertEquals(88, result.getRecords().get(0).getFeeAmount());
        assertEquals("REFUND", result.getRecords().get(1).getRecordType());
        assertEquals(500, result.getRecords().get(1).getRefundAmount());
    }
}
