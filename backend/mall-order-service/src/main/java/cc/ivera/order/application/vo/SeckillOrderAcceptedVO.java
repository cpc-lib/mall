package cc.ivera.order.application.vo;

import lombok.Data;

/**
 * 秒杀抢购请求受理结果：异步下单返回 QUEUED，同步回退返回 SUCCESS。
 */
@Data
public class SeckillOrderAcceptedVO {

    private String requestId;

    /** QUEUED / SUCCESS / FAILED */
    private String status;

    private String orderNo;

    private String reason;
}
