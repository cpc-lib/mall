package cc.ivera.payment.application.impl;

import cc.ivera.api.order.OrderPaymentApi;
import cc.ivera.api.order.OrderStatusCommandApi;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.payment.application.PaymentOrderService;
import cc.ivera.payment.application.PaymentSuccessService;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.YunGouOsPayVO;
import cc.ivera.payment.domain.enums.PayType;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.YunGouOsChannelGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.model.PaymentOrder;
import cc.ivera.payment.domain.policy.YunGouOsSignPolicy;
import cc.ivera.payment.domain.repository.PaymentOrderRepository;
import cc.ivera.order.domain.enums.OrderStatus;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class YunGouOsPayServiceImplTest {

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
    private YunGouOsChannelGateway yunGouOsChannelGateway;
    @Mock
    private DistributedLockTemplate distributedLockTemplate;

    private YunGouOsPayServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new YunGouOsPayServiceImpl(
            orderPaymentApi,
            orderStatusCommandApi,
            paymentOrderService,
            paymentOrderRepository,
            paymentConfigGateway,
            paymentSuccessService,
            yunGouOsChannelGateway,
            distributedLockTemplate
        );
        lenient().when(distributedLockTemplate.execute(anyString(), anyLong(), any(Supplier.class))).thenAnswer(inv -> {
            Supplier<?> supplier = inv.getArgument(2);
            return supplier.get();
        });
    }

    @Test
    void nativePayShouldCreatePaymentOrderAndReturnCodeUrl() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD001");
        order.setTitle("Java课程");
        order.setTotalFee(199);
        order.setPaymentType(PayType.YUNGOUOS_WXPAY.getType());
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());
        order.setOrderStatus(OrderStatus.NOTPAY.getType());

        PaymentAppConfig config = buildConfig(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);
        PaymentOrder paymentOrder = new PaymentOrder();
        paymentOrder.setPaymentNo("PMO001");
        paymentOrder.setOrderNo("ORD001");
        paymentOrder.setChannel(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);
        paymentOrder.setRequestAmount(199);

        when(orderPaymentApi.getOrderByOrderNo("ORD001")).thenReturn(order);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY))
            .thenReturn(config);
        when(paymentOrderService.startPayment(order, PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY))
            .thenReturn(paymentOrder);
        when(yunGouOsChannelGateway.nativePay(
            eq(config),
            eq(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY),
            eq("PMO001"),
            eq("1.99"),
            eq("Java课程"),
            eq("ORD001"),
            eq("https://demo.example.com/api/yungouos-pay/wxpay/notify")))
            .thenReturn("weixin://wxpay/bizpayurl?pr=test");

        YunGouOsPayVO vo = service.nativePayByOrderNo("ORD001", null);

        assertEquals("ORD001", vo.getOrderNo());
        assertEquals("PMO001", vo.getPaymentNo());
        assertEquals("weixin://wxpay/bizpayurl?pr=test", vo.getCodeUrl());
        verify(paymentOrderService).markPaying("PMO001", "weixin://wxpay/bizpayurl?pr=test");
        verify(orderPaymentApi).saveCodeUrl("ORD001", "weixin://wxpay/bizpayurl?pr=test");
    }

    @Test
    void processPayNotifyShouldRejectAmountMismatchAndAcceptValidCallback() {
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PMO001");
        po.setOrderNo("ORD001");
        po.setChannel(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);
        po.setRequestAmount(100);

        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD001");
        order.setTotalFee(100);

        PaymentAppConfig config = buildConfig(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);
        when(paymentOrderRepository.findByPaymentNo("PMO001")).thenReturn(po);
        when(orderPaymentApi.getOrderByOrderNo("ORD001")).thenReturn(order);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY))
            .thenReturn(config);

        Map<String, String> mismatch = signedNotify("PMO001", "1529637931", "0.50", config.getYungouosKey());
        assertFalse(service.processPayNotify(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY, mismatch));
        verify(paymentSuccessService, never()).handlePaymentSuccess(any(OrderInfo.class), anyString(), anyString(), any());

        Map<String, String> valid = signedNotify("PMO001", "1529637931", "1.00", config.getYungouosKey());
        assertTrue(service.processPayNotify(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY, valid));
        verify(paymentSuccessService).handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY, "WX4200001", 100);
    }

    @Test
    void checkOrderStatusShouldNotCloseWhenChannelPaid() {
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD002");
        order.setPaymentType(PayType.YUNGOUOS_ALIPAY.getType());
        order.setLegacyStatus(OrderStatus.NOTPAY.getType());
        order.setOrderStatus(OrderStatus.NOTPAY.getType());

        PaymentOrder active = new PaymentOrder();
        active.setPaymentNo("PMO002");
        active.setOrderNo("ORD002");
        active.setChannel(PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY);
        active.setRequestAmount(250);

        PaymentAppConfig config = buildConfig(PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY);
        when(orderPaymentApi.getOrderByOrderNo("ORD002")).thenReturn(order);
        when(paymentOrderRepository.findActiveByOrderNoAndChannel("ORD002", PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY))
            .thenReturn(active);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY))
            .thenReturn(config);
        when(yunGouOsChannelGateway.queryOrder(config, "PMO002"))
            .thenReturn(new YunGouOsChannelGateway.OrderQueryResult(true, "1", "YG2", "ALI99", "2.50", null, "{}"));

        service.checkOrderStatus("ORD002");

        verify(paymentSuccessService).handlePaymentSuccess(order, PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY, "ALI99", 250);
        verify(yunGouOsChannelGateway, never()).closeOrder(any(), anyString(), anyString());
        verify(orderStatusCommandApi, never()).closeIfNotPay(eq("ORD002"), any());
    }

    @Test
    void executeRefundShouldConvertAmountToYuanAndReturnProcessing() {
        PaymentOrder po = new PaymentOrder();
        po.setPaymentNo("PMO003");
        po.setOrderNo("ORD003");
        po.setChannel(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);

        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD003");

        PaymentAppConfig config = buildConfig(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY);
        when(paymentOrderRepository.findByPaymentNo("PMO003")).thenReturn(po);
        when(orderPaymentApi.getOrderByOrderNo("ORD003")).thenReturn(order);
        when(paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY))
            .thenReturn(config);
        when(yunGouOsChannelGateway.refundOrder(
            eq(config),
            eq(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY),
            eq("PMO003"),
            eq("RF003"),
            eq("0.50"),
            eq("用户退款"),
            eq("https://demo.example.com/api/yungouos-pay/refund/notify")))
            .thenReturn(new YunGouOsChannelGateway.RefundSubmitResult("YGRF003", "0.50", "{\"code\":0}"));

        ChannelRefundCommand cmd = new ChannelRefundCommand();
        cmd.setOrderNo("ORD003");
        cmd.setPaymentNo("PMO003");
        cmd.setRefundNo("RF003");
        cmd.setChannel(PayType.YUNGOUOS_WXPAY.getType());
        cmd.setRefundAmount(50);
        cmd.setReason("用户退款");

        ChannelRefundResult result = service.executeRefund(cmd);
        assertEquals(ChannelRefundResult.Outcome.PROCESSING, result.getOutcome());
    }

    private PaymentAppConfig buildConfig(String channelCode) {
        PaymentAppConfig config = new PaymentAppConfig();
        config.setChannelCode(channelCode);
        config.setYungouosMchId("1529637931");
        config.setYungouosKey("SECRET_KEY_123");
        config.setDomain("https://api.yungouos.com");
        config.setNotifyUrl("https://demo.example.com");
        config.setDeprecated(false);
        return config;
    }

    private Map<String, String> signedNotify(String outTradeNo, String mchId, String money, String key) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("code", "1");
        map.put("orderNo", "YG001");
        map.put("outTradeNo", outTradeNo);
        map.put("payNo", "WX4200001");
        map.put("money", money);
        map.put("mchId", mchId);
        map.put("sign", YunGouOsSignPolicy.sign(map, key));
        return map;
    }
}
