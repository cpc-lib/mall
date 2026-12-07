package cc.ivera.order.application.dto;

import lombok.Data;

import java.io.Serializable;

/**
 * 秒杀异步建单消息：请求线程完成 Redis 预扣后投递，由消费者执行原同步建单逻辑。
 */
@Data
public class SeckillOrderCreateMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    private String requestId;
    private Long userId;
    private Long activityId;
    private Integer quantity;
    private String paymentType;
    private Long paymentAppId;
    private Long addressId;
    private String receiverName;
    private String receiverPhone;
    private String receiverAddress;
    /** Redis 预扣是否成功，仅预扣成功时消费者失败后才需要回补 Redis 配额 */
    private boolean preDeducted;

    public SeckillOrderRequest toOrderRequest() {
        SeckillOrderRequest request = new SeckillOrderRequest();
        request.setQuantity(quantity);
        request.setPaymentType(paymentType);
        request.setPaymentAppId(paymentAppId);
        request.setAddressId(addressId);
        request.setReceiverName(receiverName);
        request.setReceiverPhone(receiverPhone);
        request.setReceiverAddress(receiverAddress);
        return request;
    }
}
