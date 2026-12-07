package cc.ivera.order.application.impl;

import cc.ivera.api.product.ProductQueryApi;
import cc.ivera.order.application.OrderCloseMessageService;
import cc.ivera.order.application.SeckillOrderMessageService;
import cc.ivera.order.application.dto.SeckillOrderCreateMessage;
import cc.ivera.order.application.dto.SeckillOrderRequest;
import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.application.vo.SeckillOrderAcceptedVO;
import cc.ivera.order.domain.gateway.SeckillOrderResultStore;
import cc.ivera.order.domain.gateway.SeckillQuotaGate;
import cc.ivera.order.domain.gateway.SeckillQuotaGate.PreDeductResult;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.order.domain.model.SeckillOrderResult;
import cc.ivera.order.domain.repository.OrderRepository;
import cc.ivera.order.domain.repository.SeckillRepository;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.product.application.InventoryService;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import cc.ivera.user.application.ShippingAddressService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeckillServiceImplAsyncOrderTest {

    private final SeckillRepository seckillRepository = mock(SeckillRepository.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final ProductQueryApi productQueryApi = mock(ProductQueryApi.class);
    private final InventoryService inventoryService = mock(InventoryService.class);
    private final PaymentConfigGateway paymentConfigGateway = mock(PaymentConfigGateway.class);
    private final ShippingAddressService shippingAddressService = mock(ShippingAddressService.class);
    private final OrderCloseMessageService orderCloseMessageService = mock(OrderCloseMessageService.class);
    private final DistributedLockTemplate distributedLockTemplate = mock(DistributedLockTemplate.class);
    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
    private final SeckillOrderResultStore resultStore = mock(SeckillOrderResultStore.class);
    private final SeckillOrderMessageService messageService = mock(SeckillOrderMessageService.class);
    private final SeckillQuotaGate quotaGate = mock(SeckillQuotaGate.class);

    private SeckillServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SeckillServiceImpl(seckillRepository, orderRepository, productQueryApi, inventoryService,
            paymentConfigGateway, shippingAddressService, orderCloseMessageService, distributedLockTemplate,
            transactionTemplate, resultStore, messageService);
        ReflectionTestUtils.setField(service, "seckillQuotaGate", quotaGate);
        when(paymentConfigGateway.getRequiredAppConfig(5L)).thenReturn(paymentConfig());
        when(seckillRepository.findActivityById(1L)).thenReturn(activity());
    }

    @Test
    void asyncEnabledReturnsQueuedAfterPublish() {
        when(quotaGate.tryPreDeduct(1L, 7L, 1, 1)).thenReturn(PreDeductResult.OK);

        SeckillOrderAcceptedVO vo = service.placeSeckillOrder(7L, 1L, request());

        assertEquals(SeckillOrderResult.STATUS_QUEUED, vo.getStatus());
        assertNotNull(vo.getRequestId());
        verify(resultStore).markQueued(vo.getRequestId(), 7L);
        verify(messageService).sendCreateMessage(any(SeckillOrderCreateMessage.class));
    }

    @Test
    void asyncDisabledFallsBackToSynchronousCreate() {
        when(quotaGate.tryPreDeduct(1L, 7L, 1, 1)).thenReturn(PreDeductResult.OK);
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-SYNC");
        OrderDetailVO detail = new OrderDetailVO();
        detail.setOrder(order);
        SeckillServiceImpl spied = spy(service);
        doReturn(detail).when(spied).doCreateSeckillOrder(eq(7L), eq(1L), any(SeckillOrderRequest.class));
        ReflectionTestUtils.setField(spied, "asyncOrderEnabled", false);

        SeckillOrderAcceptedVO vo = spied.placeSeckillOrder(7L, 1L, request());

        assertEquals(SeckillOrderResult.STATUS_SUCCESS, vo.getStatus());
        assertEquals("ORD-SYNC", vo.getOrderNo());
        verifyNoInteractions(messageService, resultStore);
    }

    @Test
    void preDeductRejectionFailsFastWithoutPublishing() {
        when(quotaGate.tryPreDeduct(1L, 7L, 1, 1)).thenReturn(PreDeductResult.OUT_OF_STOCK);

        assertThrows(BizException.class, () -> service.placeSeckillOrder(7L, 1L, request()));

        verify(messageService, never()).sendCreateMessage(any());
        verifyNoInteractions(resultStore);
    }

    private SeckillOrderRequest request() {
        SeckillOrderRequest request = new SeckillOrderRequest();
        request.setQuantity(1);
        request.setPaymentType("Stripe");
        request.setPaymentAppId(5L);
        return request;
    }

    private PaymentAppConfig paymentConfig() {
        PaymentAppConfig config = new PaymentAppConfig();
        config.setAppId(5L);
        config.setDeprecated(false);
        return config;
    }

    private SeckillActivity activity() {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(1L);
        activity.setStatus("ENABLED");
        activity.setProductId(9L);
        activity.setProductTitle("秒杀商品");
        activity.setSeckillPrice(9900);
        activity.setOriginalPrice(19900);
        activity.setAvailableStock(10);
        activity.setPerUserLimit(1);
        return activity;
    }
}
