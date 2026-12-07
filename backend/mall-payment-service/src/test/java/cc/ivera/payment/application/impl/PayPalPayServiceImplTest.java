package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.dto.ChannelOrderQueryVO;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.PayPalPayVO;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalOrderResult;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalRefundResult;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PayPalPayServiceImplTest {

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
    private PayPalChannelGateway payPalChannelGateway;
    @Mock
    private DistributedLockTemplate distributedLockTemplate;
    @Mock
    private ChannelRefundNotifyRelayService refundNotifyRelayService;

    private PayPalPayServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(distributedLockTemplate.execute(anyString(), anyLong(), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(2)).get());
        service = new PayPalPayServiceImpl(
            orderPaymentApi,
            orderStatusCommandApi,
            paymentOrderService,
            paymentOrderRepository,
            paymentConfigGateway,
            paymentSuccessService,
            payPalChannelGateway,
            distributedLockTemplate,
            new ObjectMapper(),
            refundNotifyRelayService
        );
    }

    @Test
    void createOrderByOrderNoCreatesPayPalOrderAndPersistsApproveUrl() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-PP-1");
        order.setTitle("Java课程");
        order.setTotalFee(1990);
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());

        PaymentAppConfig cfg = paypalConfig();
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-PP-1");
        po.setOrderNo("ORD-PP-1");
        po.setChannel(PaymentConfigGateway.CHANNEL_PAYPAL);

        PayPalOrderResult created = new PayPalOrderResult(
            "PP-ORDER-1", "CREATED",
            "https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1",
            null, null, "PAY-PP-1", "{}"
        );

        when(orderPaymentApi.getOrderByOrderNo("ORD-PP-1")).thenReturn(order);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(paymentOrderService.startPayment(order, PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(po);
        when(payPalChannelGateway.createOrder(eq(cfg), eq("PAY-PP-1"), eq("ORD-PP-1"),
            eq("19.90"), eq("USD"), eq("Java课程"), anyString(), anyString())).thenReturn(created);

        PayPalPayVO vo = service.createOrderByOrderNo("ORD-PP-1");

        assertEquals("PP-ORDER-1", vo.getPaypalOrderId());
        assertEquals("https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1", vo.getApproveUrl());
        verify(paymentOrderService).markPaying("PAY-PP-1", created.approveUrl());
        verify(orderPaymentApi).saveCodeUrl("ORD-PP-1", created.approveUrl());
    }

    @Test
    void queryAndSyncStatusAutoCapturesApprovedOrderAndRecordsSuccess() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-PP-2");
        order.setTotalFee(2500);
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());

        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-PP-2");
        po.setOrderNo("ORD-PP-2");
        po.setRequestAmount(2500);
        po.setCodeUrl("https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-2");

        PaymentAppConfig cfg = paypalConfig();
        PayPalOrderResult approved = new PayPalOrderResult("PP-ORDER-2", "APPROVED", po.getCodeUrl(), null, null, "PAY-PP-2", "{}");
        PayPalOrderResult completed = new PayPalOrderResult("PP-ORDER-2", "COMPLETED", po.getCodeUrl(), "CAP-2", "25.00", "PAY-PP-2", "{}");

        when(orderPaymentApi.getOrderByOrderNo("ORD-PP-2")).thenReturn(order);
        when(paymentOrderRepository.findActiveByOrderNoAndChannel("ORD-PP-2", PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(po);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(payPalChannelGateway.getOrder(cfg, "PP-ORDER-2")).thenReturn(approved);
        when(payPalChannelGateway.captureOrder(cfg, "PP-ORDER-2")).thenReturn(completed);
        when(paymentSuccessService.handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, "CAP-2", 2500)).thenReturn(true);

        ChannelOrderQueryVO vo = service.queryAndSyncStatus("ORD-PP-2");

        assertEquals("SUCCESS", vo.getChannelTradeState());
        assertTrue(Boolean.TRUE.equals(vo.getSynced()));
        verify(payPalChannelGateway).captureOrder(cfg, "PP-ORDER-2");
    }

    @Test
    void processWebhookVerifiesAndHandlesCaptureCompleted() {
        PaymentAppConfig cfg = paypalConfig();
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-PP-3");
        order.setTotalFee(3000);

        String payload = """
            {
              "event_type": "PAYMENT.CAPTURE.COMPLETED",
              "resource": {
                "id": "CAP-3",
                "custom_id": "ORD-PP-3",
                "amount": { "currency_code": "USD", "value": "30.00" }
              }
            }
            """;

        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(payPalChannelGateway.verifyWebhookSignature(eq(cfg), any(), eq(payload))).thenReturn(true);
        when(orderPaymentApi.getOrderByOrderNo("ORD-PP-3")).thenReturn(order);

        boolean ok = service.processWebhook(Map.of("PAYPAL-TRANSMISSION-ID", "tx-1"), payload);

        assertTrue(ok);
        verify(paymentSuccessService).handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_PAYPAL, "CAP-3", 3000);
    }

    @Test
    void executeRefundCallsPayPalCaptureRefund() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-PP-4");
        PaymentAppConfig cfg = paypalConfig();
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PAY-PP-4");
        po.setOrderNo("ORD-PP-4");
        po.setChannelOrderNo("CAP-4");

        ChannelRefundCommand cmd = new ChannelRefundCommand();
        cmd.setOrderNo("ORD-PP-4");
        cmd.setPaymentNo("PAY-PP-4");
        cmd.setRefundNo("REF-PP-4");
        cmd.setRefundAmount(1500);
        cmd.setReason("用户退款");

        when(orderPaymentApi.getOrderByOrderNo("ORD-PP-4")).thenReturn(order);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(paymentOrderRepository.findByPaymentNo("PAY-PP-4")).thenReturn(po);
        when(payPalChannelGateway.refundCapture(cfg, "CAP-4", "REF-PP-4", "15.00", "USD", "用户退款"))
            .thenReturn(new PayPalRefundResult("PP-REF-4", "COMPLETED", "15.00", "{}"));

        ChannelRefundResult result = service.executeRefund(cmd);

        assertEquals("PP-REF-4", result.getChannelRefundId());
        assertEquals(ChannelRefundResult.Outcome.SUCCESS, result.getOutcome());
    }

    @Test
    void processRefundWebhookVerifiesAndReturnsSyncResult() {
        PaymentAppConfig cfg = paypalConfig();
        String payload = """
            {
              "event_type": "PAYMENT.CAPTURE.REFUNDED",
              "resource": {
                "id": "PP-REF-99",
                "invoice_id": "REF-PP-99",
                "status": "COMPLETED",
                "amount": { "currency_code": "USD", "value": "12.50" }
              }
            }
            """;
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(payPalChannelGateway.verifyWebhookSignature(eq(cfg), any(), eq(payload))).thenReturn(true);

        ChannelRefundSyncResult sync = service.processRefundWebhook(Map.of("PAYPAL-TRANSMISSION-ID", "tx-99"), payload);

        assertNotNull(sync);
        assertEquals("REF-PP-99", sync.getRefundNo());
        assertEquals("PP-REF-99", sync.getChannelRefundId());
        assertEquals(ChannelRefundState.SUCCESS, sync.getState());
        assertEquals(1250, sync.getRefundAmount());
    }

    @Test
    void processRefundWebhookRejectsInvalidSignature() {
        PaymentAppConfig cfg = paypalConfig();
        when(paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL)).thenReturn(cfg);
        when(payPalChannelGateway.verifyWebhookSignature(eq(cfg), any(), anyString())).thenReturn(false);

        assertThrows(BizException.class,
            () -> service.processRefundWebhook(Map.of(), "{\"event_type\":\"PAYMENT.CAPTURE.REFUNDED\"}"));
    }

    private PaymentAppConfig paypalConfig() {
        PaymentAppConfig cfg = new PaymentAppConfig();
        cfg.setAppId(4L);
        cfg.setChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        cfg.setDeprecated(false);
        cfg.setPaypalClientId("client_id_test");
        cfg.setPaypalClientSecret("client_secret_test");
        cfg.setPaypalWebhookId("WH-123");
        cfg.setPaypalCurrency("USD");
        return cfg;
    }
}
