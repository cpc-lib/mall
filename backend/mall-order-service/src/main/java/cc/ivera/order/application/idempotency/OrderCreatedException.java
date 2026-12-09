package cc.ivera.order.application.idempotency;

/**
 * 下单副作用（订单已落库）成功、但响应装配失败时抛出。
 * 幂等层据此把请求记录推进为 SUCCESS，禁止同 key 重试再次建单。
 */
public class OrderCreatedException extends RuntimeException {

    private final String orderNo;

    public OrderCreatedException(String orderNo, String message, Throwable cause) {
        super(message, cause);
        this.orderNo = orderNo;
    }

    public String getOrderNo() {
        return orderNo;
    }
}
