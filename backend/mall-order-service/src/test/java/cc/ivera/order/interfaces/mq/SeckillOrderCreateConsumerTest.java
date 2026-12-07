package cc.ivera.order.interfaces.mq;

import cc.ivera.order.application.SeckillService;
import cc.ivera.order.application.dto.SeckillOrderCreateMessage;
import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.domain.gateway.SeckillOrderResultStore;
import cc.ivera.order.domain.gateway.SeckillQuotaGate;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.mq.ConsumerDedupeService;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeckillOrderCreateConsumerTest {

    private final SeckillService seckillService = mock(SeckillService.class);
    private final ConsumerDedupeService consumerDedupeService = mock(ConsumerDedupeService.class);
    private final SeckillOrderResultStore resultStore = mock(SeckillOrderResultStore.class);
    private final SeckillQuotaGate quotaGate = mock(SeckillQuotaGate.class);
    private final Channel channel = mock(Channel.class);
    private final SeckillOrderCreateConsumer consumer = new SeckillOrderCreateConsumer(
        seckillService, consumerDedupeService, resultStore, quotaGate);

    @Test
    void duplicateRequestIsAckedWithoutCreatingOrder() throws Exception {
        SeckillOrderCreateMessage message = message();
        when(consumerDedupeService.isConsumed(SeckillOrderCreateConsumer.CONSUMER, "REQ-1")).thenReturn(true);

        consumer.handle(message, channel, 5L);

        verify(channel).basicAck(5L, false);
        verifyNoInteractions(seckillService);
        verify(resultStore, never()).markSuccess(anyString(), anyLong(), anyString());
    }

    @Test
    void successWritesResultThenDedupeThenAck() throws Exception {
        SeckillOrderCreateMessage message = message();
        OrderInfo order = new OrderInfo();
        order.setOrderNo("ORD-1");
        OrderDetailVO detail = new OrderDetailVO();
        detail.setOrder(order);
        when(seckillService.doCreateSeckillOrder(eq(7L), eq(1L), any())).thenReturn(detail);

        consumer.handle(message, channel, 6L);

        InOrder ordered = inOrder(seckillService, resultStore, consumerDedupeService, channel);
        ordered.verify(seckillService).doCreateSeckillOrder(eq(7L), eq(1L), any());
        ordered.verify(resultStore).markSuccess("REQ-1", 7L, "ORD-1");
        ordered.verify(consumerDedupeService).markConsumed(SeckillOrderCreateConsumer.CONSUMER, "REQ-1");
        ordered.verify(channel).basicAck(6L, false);
    }

    @Test
    void businessFailureWritesFailedRollsBackPreDeductThenAcks() throws Exception {
        SeckillOrderCreateMessage message = message();
        doThrow(new BizException("秒杀库存不足，已抢光"))
            .when(seckillService).doCreateSeckillOrder(eq(7L), eq(1L), any());

        consumer.handle(message, channel, 7L);

        InOrder ordered = inOrder(seckillService, resultStore, quotaGate, consumerDedupeService, channel);
        ordered.verify(seckillService).doCreateSeckillOrder(eq(7L), eq(1L), any());
        ordered.verify(resultStore).markFailed("REQ-1", 7L, "秒杀库存不足，已抢光");
        ordered.verify(quotaGate).rollbackQuota(1L, 7L, 1);
        ordered.verify(consumerDedupeService).markConsumed(SeckillOrderCreateConsumer.CONSUMER, "REQ-1");
        ordered.verify(channel).basicAck(7L, false);
    }

    @Test
    void systemFailurePropagatesForRetryWithoutAck() throws Exception {
        SeckillOrderCreateMessage message = message();
        doThrow(new IllegalStateException("db down"))
            .when(seckillService).doCreateSeckillOrder(eq(7L), eq(1L), any());

        assertThrows(IllegalStateException.class, () -> consumer.handle(message, channel, 8L));

        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(consumerDedupeService, never()).markConsumed(anyString(), anyString());
        verify(resultStore, never()).markFailed(anyString(), anyLong(), anyString());
    }

    private SeckillOrderCreateMessage message() {
        SeckillOrderCreateMessage message = new SeckillOrderCreateMessage();
        message.setRequestId("REQ-1");
        message.setUserId(7L);
        message.setActivityId(1L);
        message.setQuantity(1);
        message.setPaymentType("Stripe");
        message.setPaymentAppId(5L);
        message.setPreDeducted(true);
        return message;
    }
}
