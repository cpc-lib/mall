package cc.ivera.order.infrastructure.mq;

import cc.ivera.order.application.SeckillOrderMessageService;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * 秒杀异步建单拓扑：MANUAL ACK + Spring Retry，重试耗尽后进入 Failure 队列，Parking Lot 人工隔离。
 */
@Configuration
@ConditionalOnProperty(name = "seckill.async-order.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillOrderRabbitConfig {

    public static final String SECKILL_ORDER_FAILURE_EXCHANGE = "seckill.order.failure.exchange";
    public static final String SECKILL_ORDER_CREATE_QUEUE = "seckill.order.create.queue";
    public static final String SECKILL_ORDER_CREATE_FAILURE_QUEUE = "seckill.order.create.failure.queue";
    public static final String SECKILL_ORDER_PARKING_LOT_QUEUE = "seckill.order.parking.queue";
    public static final String SECKILL_ORDER_CREATE_FAILURE_ROUTING_KEY = "seckill.order.create.failure";
    public static final String SECKILL_ORDER_PARKING_LOT_ROUTING_KEY = "seckill.order.parking";

    @Bean(name = "seckillOrderExchange")
    public DirectExchange seckillOrderExchange() {
        return new DirectExchange(SeckillOrderMessageService.EXCHANGE, true, false);
    }

    @Bean(name = "seckillOrderFailureExchange")
    public DirectExchange seckillOrderFailureExchange() {
        return new DirectExchange(SECKILL_ORDER_FAILURE_EXCHANGE, true, false);
    }

    @Bean(name = "seckillOrderCreateQueue")
    public Queue seckillOrderCreateQueue() {
        Map<String, Object> args = new HashMap<>();
        args.put("x-dead-letter-exchange", SECKILL_ORDER_FAILURE_EXCHANGE);
        args.put("x-dead-letter-routing-key", SECKILL_ORDER_CREATE_FAILURE_ROUTING_KEY);
        return new Queue(SECKILL_ORDER_CREATE_QUEUE, true, false, false, args);
    }

    @Bean(name = "seckillOrderCreateFailureQueue")
    public Queue seckillOrderCreateFailureQueue() {
        return new Queue(SECKILL_ORDER_CREATE_FAILURE_QUEUE, true);
    }

    @Bean(name = "seckillOrderParkingLotQueue")
    public Queue seckillOrderParkingLotQueue() {
        return new Queue(SECKILL_ORDER_PARKING_LOT_QUEUE, true);
    }

    @Bean
    public Binding seckillOrderCreateBinding(@Qualifier("seckillOrderCreateQueue") Queue seckillOrderCreateQueue,
                                             @Qualifier("seckillOrderExchange") DirectExchange seckillOrderExchange) {
        return BindingBuilder.bind(seckillOrderCreateQueue)
            .to(seckillOrderExchange)
            .with(SeckillOrderMessageService.CREATE_ROUTING_KEY);
    }

    @Bean
    public Binding seckillOrderCreateFailureBinding(@Qualifier("seckillOrderCreateFailureQueue") Queue seckillOrderCreateFailureQueue,
                                                    @Qualifier("seckillOrderFailureExchange") DirectExchange seckillOrderFailureExchange) {
        return BindingBuilder.bind(seckillOrderCreateFailureQueue)
            .to(seckillOrderFailureExchange)
            .with(SECKILL_ORDER_CREATE_FAILURE_ROUTING_KEY);
    }

    @Bean
    public Binding seckillOrderParkingLotBinding(@Qualifier("seckillOrderParkingLotQueue") Queue seckillOrderParkingLotQueue,
                                                 @Qualifier("seckillOrderFailureExchange") DirectExchange seckillOrderFailureExchange) {
        return BindingBuilder.bind(seckillOrderParkingLotQueue)
            .to(seckillOrderFailureExchange)
            .with(SECKILL_ORDER_PARKING_LOT_ROUTING_KEY);
    }
}
