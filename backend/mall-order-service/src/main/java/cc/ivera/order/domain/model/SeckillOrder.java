package cc.ivera.order.domain.model;

import lombok.Data;

import java.util.Date;

/**
 * 秒杀订单关联记录领域模型（t_seckill_order）。
 */
@Data
public class SeckillOrder {
    private Long id;
    private Long activityId;
    private Long userId;
    private String orderNo;
    private Integer quantity;
    private Integer seckillPrice;
    /** CREATED / CANCELLED */
    private String status;
    private Date createTime;
    private Date updateTime;
}
