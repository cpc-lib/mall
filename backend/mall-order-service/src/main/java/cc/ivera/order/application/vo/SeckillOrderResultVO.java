package cc.ivera.order.application.vo;

import lombok.Data;

/**
 * 秒杀异步下单结果查询视图。
 */
@Data
public class SeckillOrderResultVO {

    /** QUEUED / SUCCESS / FAILED */
    private String status;

    private String orderNo;

    private String reason;
}
