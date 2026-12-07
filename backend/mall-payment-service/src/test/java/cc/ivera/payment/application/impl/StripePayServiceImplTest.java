package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.StripePayVO;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeRefundResult;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeSessionResult;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.policy.StripeSignPolicy;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StripePayServiceImplTest {

    @Mock
    private OrderPaymentApi orderPaymentApi;
    @Mock
    private OrderStatusCommandApi orderStatusCommandApi;
    @Mock
    private PaymentOrderService paymentOrderService;
    @Mock
    private PaymentOrderRepository paymentOrderRepository;
    @Mock
    private PaymentConfigGateway paymentConfigGateway;
    @Mock
    private PaymentSuccessService paymentSuccessService;
    @Mock
    private StripeChannelGateway stripeChannelGateway;
    @Mock
    private DistributedLockTemplate distributedLockTemplate;
    @Mock
    private ChannelRefundNotifyRelayService refundNotifyRelayService;

    private StripePayServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(distributedLockTemplate.execute(anyString(), anyLong(), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        service = new StripePayServiceImpl(
            orderPaymentApi,
            orderStatusCommandApi,
            paymentOrderService,
            paymentOrderRepository,
            paymentConfigGateway,
            paymentSuccessService,
            stripeChannelGateway,
            distributedLockTemplate,
            new ObjectMapper(),
            refundNotifyRelayService
        );
    }

    @Test
    void createCheckoutByOrderNoCreatesSessionAndPersistsUrl() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-STRIPE-1");
        order.setTitle("Java课程");
        order.setTotalFee(19900);
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());

        PaymentAppConfig cfg = stripeConfig();
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-STRIPE-1");
        po.setOrderNo("ORD-STRIPE-1");
        po.setChannel(PaymentConfigGateway.CHANNEL_STRIPE);

        StripeSessionResult session = new StripeSessionResult(
            "cs_test_123",
            "https://checkout.stripe.com/c/pay/cs_test_123",
            "open",
            "unpaid",
            null,
            19900L,
            "PAY-STRIPE-1",
            "{}"
        );

        when(orderPaymentApi.getOrderByOrderNo("ORD-STRIPE-1")).thenReturn(order);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);
        when(paymentOrderService.startPayment(order, PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(po);
        when(stripeChannelGateway.createCheckoutSession(eq(cfg), eq("PAY-STRIPE-1"), eq("ORD-STRIPE-1"),
            eq(19900L), eq("Java课程"), anyString(), anyString())).thenReturn(session);

        StripePayVO vo = service.createCheckoutByOrderNo("ORD-STRIPE-1");

        assertEquals("cs_test_123", vo.getSessionId());
        assertEquals("https://checkout.stripe.com/c/pay/cs_test_123", vo.getCheckoutUrl());
        assertEquals("pk_test_123", vo.getPublishableKey());
        verify(paymentOrderService).markPaying("PAY-STRIPE-1", "https://checkout.stripe.com/c/pay/cs_test_123");
        verify(orderPaymentApi).saveCodeUrl("ORD-STRIPE-1", "https://checkout.stripe.com/c/pay/cs_test_123");
    }

    @Test
    void processWebhookVerifiesSignatureAndTriggersPaymentSuccess() {
        PaymentAppConfig cfg = stripeConfig();
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-STRIPE-2");
        po.setOrderNo("ORD-STRIPE-2");
        po.setRequestAmount(5000);

        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-STRIPE-2");

        String payload = """
            {
              "id": "evt_test_1",
              "type": "checkout.session.completed",
              "data": {
                "object": {
                  "id": "cs_test_2",
                  "client_reference_id": "PAY-STRIPE-2",
                  "payment_status": "paid",
                  "payment_intent": "pi_test_999",
                  "amount_total": 5000
                }
              }
            }
            """;
        long now = Instant.now().getEpochSecond();
        String sigHeader = "t=" + now + ",v1=" + StripeSignPolicy.computeSignature(now, payload, cfg.getStripeWebhookSecret());

        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);
        when(paymentOrderRepository.findByPaymentNo("PAY-STRIPE-2")).thenReturn(po);
        when(orderPaymentApi.getOrderByOrderNo("ORD-STRIPE-2")).thenReturn(order);

        boolean ok = service.processWebhook(payload, sigHeader);

        assertTrue(ok);
        verify(paymentSuccessService).handlePaymentSuccess(
            eq(order), eq(PaymentConfigGateway.CHANNEL_STRIPE), eq("pi_test_999"), eq(5000)
        );
    }

    @Test
    void processWebhookRejectsInvalidSignature() {
        PaymentAppConfig cfg = stripeConfig();
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);

        boolean ok = service.processWebhook("{\"type\":\"checkout.session.completed\"}", "t=1700000000,v1=deadbeef");

        assertFalse(ok);
        verify(paymentSuccessService, never()).handlePaymentSuccess(any(OrderInfo.class), anyString(), anyString(), anyInt());
        verify(paymentSuccessService, never()).handlePaymentSuccess(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void checkOrderStatusExpiresOpenSessionAndClosesUnpaidOrder() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-STRIPE-3");
        order.setTotalFee(1000);
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());

        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-STRIPE-3");
        po.setOrderNo("ORD-STRIPE-3");
        po.setChannel(PaymentConfigGateway.CHANNEL_STRIPE);
        po.setCodeUrl("https://checkout.stripe.com/c/pay/cs_test_open_3");

        PaymentAppConfig cfg = stripeConfig();
        StripeSessionResult openSession = new StripeSessionResult(
            "cs_test_open_3", po.getCodeUrl(), "open", "unpaid", null, 1000L, "PAY-STRIPE-3", "{}");

        when(orderPaymentApi.getOrderByOrderNo("ORD-STRIPE-3")).thenReturn(order);
        when(paymentOrderRepository.findActiveByOrderNoAndChannel("ORD-STRIPE-3", PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(po);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);
        when(stripeChannelGateway.retrieveCheckoutSession(cfg, "cs_test_open_3")).thenReturn(openSession);

        service.checkOrderStatus("ORD-STRIPE-3");

        verify(stripeChannelGateway).expireCheckoutSession(cfg, "cs_test_open_3");
        verify(orderStatusCommandApi).closeIfNotPay("ORD-STRIPE-3", OrderStatus.CLOSED);
    }

    @Test
    void executeRefundCallsStripeRefundAndMapsSuccessOutcome() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-STRIPE-4");
        PaymentAppConfig cfg = stripeConfig();
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-STRIPE-4");
        po.setOrderNo("ORD-STRIPE-4");
        po.setChannelOrderNo("pi_test_444");

        ChannelRefundCommand cmd = new ChannelRefundCommand();
        cmd.setOrderNo("ORD-STRIPE-4");
        cmd.setPaymentNo("PAY-STRIPE-4");
        cmd.setRefundNo("REF-STRIPE-4");
        cmd.setRefundAmount(2500);
        cmd.setReason("用户申请退款");

        when(orderPaymentApi.getOrderByOrderNo("ORD-STRIPE-4")).thenReturn(order);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);
        when(paymentOrderRepository.findByPaymentNo("PAY-STRIPE-4")).thenReturn(po);
        when(stripeChannelGateway.createRefund(eq(cfg), eq("pi_test_444"), eq("REF-STRIPE-4"), eq(2500L), anyString()))
            .thenReturn(new StripeRefundResult("re_test_444", "succeeded", 2500L, null, "{}"));

        ChannelRefundResult result = service.executeRefund(cmd);

        assertEquals("re_test_444", result.getChannelRefundId());
        assertEquals(ChannelRefundResult.Outcome.SUCCESS, result.getOutcome());
    }

    @Test
    void applePayInheritsMasterStripeCredentialsWhenNotOverridden() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-AP-1");
        order.setTitle("iPhone 配件");
        order.setTotalFee(9900);
        order.setPaymentType("Apple Pay");
        order.setPaymentChannelCode(PaymentConfigGateway.CHANNEL_APPLE_PAY);
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());

        PaymentAppConfig appleCfg = new PaymentAppConfig();
        appleCfg.setChannelCode(PaymentConfigGateway.CHANNEL_APPLE_PAY);
        appleCfg.setDeprecated(false);
        PaymentAppConfig masterStripe = stripeConfig();

        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-AP-1");
        po.setOrderNo("ORD-AP-1");
        po.setChannel(PaymentConfigGateway.CHANNEL_APPLE_PAY);

        StripeSessionResult session = new StripeSessionResult(
            "cs_test_ap_1", "https://checkout.stripe.com/c/pay/cs_test_ap_1",
            "open", "unpaid", null, 9900L, "PAY-AP-1", "{}");

        when(orderPaymentApi.getOrderByOrderNo("ORD-AP-1")).thenReturn(order);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_APPLE_PAY)).thenReturn(appleCfg);
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(masterStripe);
        when(paymentOrderService.startPayment(order, PaymentConfigGateway.CHANNEL_APPLE_PAY)).thenReturn(po);
        when(stripeChannelGateway.createCheckoutSession(eq(appleCfg), eq("PAY-AP-1"), eq("ORD-AP-1"),
            eq(9900L), eq("iPhone 配件"), anyString(), anyString())).thenReturn(session);

        StripePayVO vo = service.createCheckoutByOrderNo("ORD-AP-1");

        assertEquals(PaymentConfigGateway.CHANNEL_APPLE_PAY, vo.getChannelCode());
        assertEquals("sk_test_123", appleCfg.getStripeSecretKey());
        assertEquals("pk_test_123", vo.getPublishableKey());
    }

    @Test
    void processRefundWebhookVerifiesSignatureAndReturnsSyncResult() {
        PaymentAppConfig cfg = stripeConfig();
        String payload = """
            {
              "id": "evt_ref_1",
              "type": "refund.updated",
              "data": {
                "object": {
                  "id": "re_test_888",
                  "status": "succeeded",
                  "amount": 1800,
                  "metadata": {
                    "refund_no": "REF-STRIPE-888",
                    "order_no": "ORD-STRIPE-888"
                  }
                }
              }
            }
            """;
        long now = Instant.now().getEpochSecond();
        String sigHeader = "t=" + now + ",v1=" + StripeSignPolicy.computeSignature(now, payload, cfg.getStripeWebhookSecret());
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);

        ChannelRefundSyncResult sync = service.processRefundWebhook(payload, sigHeader);

        assertNotNull(sync);
        assertEquals("REF-STRIPE-888", sync.getRefundNo());
        assertEquals("re_test_888", sync.getChannelRefundId());
        assertEquals(ChannelRefundState.SUCCESS, sync.getState());
        assertEquals(1800, sync.getRefundAmount());
    }

    @Test
    void processRefundWebhookRejectsInvalidSignature() {
        PaymentAppConfig cfg = stripeConfig();
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE)).thenReturn(cfg);

        assertThrows(BizException.class,
            () -> service.processRefundWebhook("{\"type\":\"refund.updated\"}", "t=1700000000,v1=bad"));
    }

    private PaymentAppConfig stripeConfig() {
        PaymentAppConfig cfg = new PaymentAppConfig();
        cfg.setAppId(1L);
        cfg.setChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        cfg.setDeprecated(false);
        cfg.setStripeSecretKey("sk_test_123");
        cfg.setStripePublishableKey("pk_test_123");
        cfg.setStripeWebhookSecret("whsec_test_123");
        cfg.setStripeCurrency("cny");
        return cfg;
    }
}
