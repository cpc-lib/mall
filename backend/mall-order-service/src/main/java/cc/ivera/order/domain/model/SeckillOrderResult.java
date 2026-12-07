package cc.ivera.order.domain.model;

import lombok.Data;

/**
 * 秒杀异步下单结果：请求线程写入 QUEUED，消费者回写 SUCCESS/FAILED。
 */
@Data
public class SeckillOrderResult {

    public static final String STATUS_QUEUED = "QUEUED";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    private String requestId;
    private Long userId;
    private String status;
    private String orderNo;
    private String reason;
}
